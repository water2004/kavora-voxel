package dev.kavora.sdk;

import com.mojang.renderpearl.api.device.BackendCreationException;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import net.fabricmc.loader.api.FabricLoader;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.util.*;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Fabric packages are constant for a launch. Requirements and results are
 * queried for the actual instance and physical/logical device each time. */
public record AddonSupport(String provider, Result reconstruction, Result frameGeneration, int maxGenerated) {
    public enum Status { REQUESTED, FOUND, UNSUPPORTED, REQUIRES_EXTENSIONS, UNAVAILABLE, ERROR }
    public record Result(Status state, String detail) {
        List<String> requests() { return state == Status.REQUESTED ? detail.lines().toList() : List.of(); }
    }

    static final Logger LOG = LoggerFactory.getLogger("Kavora SDK");
    private static final String KEY = "kavora:provider";
    private static final List<String> PROVIDERS = List.of("dlss", "fsr", "xess");
    private static final List<NativePack> PACKS = installed();

    static NativePack pack(String name) {
        return PACKS.stream().filter(pack -> pack.name().equals(name)).findFirst().orElseThrow();
    }

    public static String provider(int value) {
        return value > 0 && value <= PROVIDERS.size() ? PROVIDERS.get(value - 1) : "";
    }

    /** All FG inputs are RGBA8. Only the FidelityFX output uses RGB11/11/10. */
    public static boolean packedOutput(int selection) {
        return provider(selection).equals("fsr");
    }

    public boolean supports(int selection, boolean interpolation) {
        return provider.equals(provider(selection)) && (interpolation ? maxGenerated > 0 : reconstruction.state == Status.FOUND);
    }

    private static List<NativePack> installed() {
        var loader = FabricLoader.getInstance();
        var root = loader.getGameDir().resolve(".kavora/native");
        var platform = NativePack.platform();
        var packs = new ArrayList<NativePack>();
        // Fabric resolves a unique container per ID. Providers are inert data archives.
        for (String name : PROVIDERS) {
            var mod = loader.getModContainer("kavora-" + name).orElse(null);
            if (mod == null) continue;
            var metadata = mod.getMetadata();
            try {
                if (!metadata.containsCustomValue(KEY) || metadata.getCustomValue(KEY).getAsNumber().doubleValue() != 1)
                    throw new IOException("Incompatible provider ABI");
                var pack = NativePack.unpack(mod, name, platform, root);
                if (pack == null) LOG.info("Skipping SDK {}, no binaries for {}", name, platform);
                else packs.add(pack);
            } catch (IOException | RuntimeException error) {
                LOG.warn("Skipping invalid SDK pack {}", name, error);
            }
        }
        return List.copyOf(packs);
    }

    public static void requestInstance(Set<String> available, Set<String> enabled, VkApplicationInfo app) {
        if (PACKS.isEmpty()) return;
        for (var report : inspect(null, null, null, null)) {
            for (var effect : List.of(report.reconstruction, report.frameGeneration)) {
                for (var request : effect.requests()) {
                    if (request.startsWith("api.")) {
                        try {
                            int version = Integer.parseUnsignedInt(request.substring(4));
                            if (version > app.apiVersion() && version <= VK.getInstanceVersionSupported())
                                app.apiVersion(version);
                        } catch (NumberFormatException invalid) {
                            LOG.warn("Invalid SDK API request {} from {}", request, report.provider);
                        }
                    } else if (available.contains(request)) enabled.add(request);
                }
            }
        }
    }

    private static Map<String, VulkanFeature> features() {
        // Use the individual 1.3 feature struct. A Vulkan13Features block
        // would duplicate RenderPearl's dynamic rendering and sync2 structs.
        var vk12 = VulkanFeatureSets.VK12_FEATURES_STRUCT;
        return Map.of(
                "vk10.shaderStorageImageWriteWithoutFormat", new VulkanFeature(
                        VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageWriteWithoutFormat"),
                "vk12.bufferDeviceAddress", new VulkanFeature(vk12, "bufferDeviceAddress"),
                "vk12.scalarBlockLayout", new VulkanFeature(vk12, "scalarBlockLayout"),
                "vk12.shaderInt8", new VulkanFeature(vk12, "shaderInt8"),
                "vk13.shaderIntegerDotProduct", new VulkanFeature(
                        new VulkanPNextStruct(VkPhysicalDeviceShaderIntegerDotProductFeatures.class), "shaderIntegerDotProduct"),
                "ext.mutableDescriptorType", new VulkanFeature(
                        new VulkanPNextStruct(VkPhysicalDeviceMutableDescriptorTypeFeaturesEXT.class), "mutableDescriptorType"));
    }

    private static final FeatureSet INPUT_FORMATS = new FeatureSet("Kavora reconstruction inputs",
            Set.of(), Set.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageExtendedFormats")));

    public static FeatureSet requestDevice(FeatureSet base, VkPhysicalDevice gpu, Set<String> instanceExtensions) {
        if (PACKS.isEmpty()) return base;
        var known = features();
        FeatureSet enabled = base;
        try {
            if (!base.contains(INPUT_FORMATS)) {
                if (!INPUT_FORMATS.isSupported(gpu)) return base;
                enabled = base.composite(INPUT_FORMATS);
            }
        } catch (BackendCreationException | RuntimeException unavailable) {
            LOG.warn("Reconstruction storage formats unavailable", unavailable);
            return base;
        }
        // The FidelityFX Vulkan backend selects a derivative shader by
        // physical device support. Match its optional device permutation.
        if (PACKS.stream().anyMatch(pack -> pack.name().equals("fsr"))) {
            for (var feature : List.of(new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderInt16"),
                    new VulkanFeature(VulkanFeatureSets.VK12_FEATURES_STRUCT, "shaderFloat16"),
                    new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageReadWithoutFormat"),
                    new VulkanFeature(VulkanFeatureSets.VK10_FEATURES_STRUCT, "shaderStorageImageWriteWithoutFormat"))) {
                var featureSet = new FeatureSet("FidelityFX " + feature,Set.of(),Set.of(feature));
                try {
                    if (!enabled.contains(featureSet) && featureSet.isSupported(gpu)) enabled = enabled.composite(featureSet);
                } catch (BackendCreationException | RuntimeException unavailable) {
                    LOG.debug("Optional SDK capability unavailable",unavailable);
                }
            }
            var derivatives = new FeatureSet("FidelityFX compute derivatives",
                    Set.of("VK_KHR_compute_shader_derivatives"),Set.of(new VulkanFeature(
                    new VulkanPNextStruct(VkPhysicalDeviceComputeShaderDerivativesFeaturesKHR.class),
                    "computeDerivativeGroupLinear")));
            try {
                if (derivatives.isSupported(gpu)) enabled = enabled.composite(derivatives);
            } catch (BackendCreationException | RuntimeException unavailable) {
                LOG.debug("Compute derivatives unavailable", unavailable);
            }
        }
        for (var report : inspect(gpu, null, instanceExtensions, null)) {
            for (var effect : List.of(report.reconstruction, report.frameGeneration)) {
                if (effect.state != Status.REQUESTED) continue;
                var extensions = new HashSet<String>();
                var bits = new HashSet<VulkanFeature>();
                for (String name : effect.requests()) {
                    var bit = known.get(name);
                    if (bit != null) bits.add(bit);
                    else extensions.add(name);
                }
                var group = new FeatureSet("Kavora " + report.provider, extensions, bits);
                if (enabled.contains(group)) continue;
                try {
                    if (group.isSupported(gpu)) {
                        enabled = enabled.composite(group);
                        LOG.info("Enabling SDK {} requirements {}", report.provider, effect.requests());
                    }
                } catch (BackendCreationException | RuntimeException error) {
                    LOG.warn("Skipping optional feature set {}", group.name(), error);
                }
            }
        }
        return enabled;
    }

    public static List<AddonSupport> discover(VulkanDevice backend, FeatureSet enabled) {
        if (PACKS.isEmpty() || !enabled.contains(INPUT_FORMATS)) return List.of();
        var names = new HashSet<>(enabled.extensions());
        features().forEach((key, bit) -> { if (enabled.features().contains(bit)) names.add(key); });
        var device = backend.vkDevice();
        return inspect(device.getPhysicalDevice(), device, backend.instance().getEnabledExtensions(), names);
    }

    private static List<AddonSupport> inspect(VkPhysicalDevice gpu, VkDevice device,
                                              Set<String> instanceExtensions, Set<String> deviceExtensions) {
        int api = 0;
        if (gpu != null) {
            try (var stack = MemoryStack.stackPush()) {
                var props = VkPhysicalDeviceProperties.malloc(stack);
                VK10.vkGetPhysicalDeviceProperties(gpu, props);
                api = Math.min(props.apiVersion(), gpu.getInstance().getCapabilities().apiVersion);
            }
        }
        var host = new NativeProbe.Host(
                gpu == null ? 0 : gpu.getInstance().address(), gpu == null ? 0 : gpu.address(),
                device == null ? 0 : device.address(), device == null ? 0 : device.getCapabilities().vkGetDeviceProcAddr,
                api, instanceExtensions, deviceExtensions);
        var results = new ArrayList<AddonSupport>();
        for (var pack : PACKS) {
            AddonSupport report;
            try (var scope = Arena.ofConfined()) {
                var probe = new NativeProbe(scope, pack, host);
                var sr = probe.inspect(1);
                var fg = probe.inspect(2);
                int generated = device != null && fg.state == Status.FOUND ? probe.maxGenerated() : 0;
                report = new AddonSupport(pack.name(),sr,fg,generated);
            } catch (IOException | RuntimeException | LinkageError error) {
                var failure = new Result(Status.ERROR, error.toString());
                report = new AddonSupport(pack.name(), failure, failure, 0);
                LOG.warn("Could not probe optional SDK {}", pack.name(), error);
            }
            if (device != null) LOG.info("SDK {} on {} | reconstruction {} | frame generation {} | max generated frames {}",
                    pack.name(), NativePack.platform(), report.reconstruction, report.frameGeneration, report.maxGenerated);
            results.add(report);
        }
        return List.copyOf(results);
    }
}
