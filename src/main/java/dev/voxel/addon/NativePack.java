package dev.voxel.addon;

import net.fabricmc.loader.api.ModContainer;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Expand a single installed Fabric mod into its own content-addressed directory.
 * The manifest detects corruption. Trust in the source still comes from installing the mod. */
record NativePack(String name, Path library) {
    private static final Pattern ENTRY = Pattern.compile("([a-f0-9]{64})  ([a-z0-9_]+[.](?:dll|so|dylib))");

    static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String cpu = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        String arch = switch (cpu) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "aarch64";
            default -> cpu;
        };
        return (os.startsWith("win") ? "windows" : os.startsWith("mac") ? "macos" : os) + "-" + arch;
    }

    static NativePack unpack(ModContainer mod, String name, String platform, Path root) throws IOException {
        String prefix = "native/" + platform + "/";
        Path manifest = mod.findPath(prefix + "files.sha256").orElse(null);
        if (manifest == null) return null;
        Path folder = root.resolve(name).resolve(hash(manifest));
        Files.createDirectories(folder);
        String expected = System.mapLibraryName("kv_" + name);
        Path library = null;
        for (String entry : Files.readAllLines(manifest)) {
            var fields = ENTRY.matcher(entry);
            if (!fields.matches()) throw new IOException("Invalid native manifest entry");
            String file = fields.group(2);
            Path source = mod.findPath(prefix + file).orElseThrow(() -> new IOException("Missing " + file));
            Path target = folder.resolve(file);
            verifyOrCopy(source, target, fields.group(1));
            if (expected.equals(file)) library = target;
        }
        if (library == null) throw new IOException("Missing bridge " + expected);
        return new NativePack(name, library.toAbsolutePath());
    }

    private static void verifyOrCopy(Path source, Path target, String digest) throws IOException {
        if (Files.isRegularFile(target, NOFOLLOW_LINKS) && hash(target).equals(digest)) return;
        Path temp = Files.createTempFile(target.getParent(), "unpack-", ".part");
        try {
            Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
            if (!hash(temp).equals(digest)) throw new IOException("Checksum mismatch for " + source);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException concurrent) {
                if (!Files.isRegularFile(target, NOFOLLOW_LINKS) || !hash(target).equals(digest)) throw concurrent;
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String hash(Path path) throws IOException {
        try (var stream = Files.newInputStream(path)) {
            var digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = new byte[64 * 1024];
            for (int n; (n = stream.read(bytes)) > 0;) digest.update(bytes, 0, n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
