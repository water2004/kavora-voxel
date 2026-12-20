package dev.voxel.test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;

import java.util.Set;
import java.util.UUID;
import static net.minecraft.world.level.block.Blocks.*;

/** Camera positions are player feet in the normal 26.3 world with seed 57. */
enum Scene {
    GRASS_TOP(112, 199.35, -38, 0, 90, 2850),
    GRASS_FRONT(112, 196.88, -39.25, 0, 0, 2850),
    GRASS_OBLIQUE(111.31, 199.17, -39.20, -30, 52, 2850),
    GRASS_ORE(110.60, 200.18, -39.31, -32, 47, 2850),
    // Register the test wall with PIGMENT before viewing its distant mesh.
    PIGMENT(.37, 199, -39, 0, 0, 7400),
    TINT(.37, 199, -83, 0, 0, 7400),
    FILAMENT(.37, 199, -143, 0, 0, 16800),
    PARALLAX(.37, 199, -143, 0, 0, 16800, new Sweep(7, 0, 0, 2, 0)),
    GLAZING(.37, 199, -143, 0, 0, 7400),
    LOWSUN(18, 193.4, -20, 98, 12, 11940),
    SANDBAR(.37, 197, -16, 0, 24, 11650),
    // Fixed sun and receiver. Cross the lighting volume on each axis independently.
    SHADE_NEAR(240, 201, -54, 0, 21, 9650),
    SHADE_SIDE(240, 201, -92, 0, 8, 9650),
    SHADE_HIGH(240, 221, -54, 0, 52, 9650),
    SHADE_OPEN(240, 221, -54, 0, 52, 9650),
    SHADE_PULL(240, 201, -54, 0, 21, 9650, new Sweep(0, 0, -38, 0, -13)),
    CONE_NEAR(342, 201, -56, 0, 17, 10100),
    CONE_SIDE(342, 206, -88, 0, 12, 10100),
    CONE_HIGH(342, 228, -56, 0, 52, 10100),
    // A single torch, a bank of cold lamps and a one-block occluder on the same receiver.
    LAMP_NEAR(496.5, 196, -18, 0, 6, 18000),
    LAMP_MID(496.5, 196, -38, 0, 3, 18000),
    LAMP_FAR(496.5, 196, -64, 0, 2, 18000),
    LAMP_PULL(496.5, 196, -18, 0, 6, 18000, new Sweep(0, 0, -46, 0, -4)),
    // Scoped takes start outside Sodium's six-chunk radius. Visit the
    // corresponding ground scene first to seed its observation record.
    SCOPEHOUSE(1055,129,936,90,21.55f,7600),
    SCOPEDECK(1029,161,947,95,36,6800),
    SCOPELIGHT(1055,129,936,90,21.55f,13400),
    SCOPEOAK(-414,153,-448,90,24,8400),
    SCOPEGRASS(-414,149,-448,101,17,3900),
    SCOPEPAN(-414,153,-448,87,24,8400,new Sweep(0,0,0,7,-1)),
    WIDEA(-414,207,-448,90,11,8400),
    SCOPEA(-414,207,-448,90,11,8400),
    SCOPEB(-414,202,-448,180,11,8400),
    SCOPEC(-414,210,-448,134,9,8400),
    SCOPED(-414,219,-448,103,7,8400),
    SCOPEE(-414,220,-448,161,14,8400),
    DOWN(-414,200,-448,0,90,8400),
    DAYLIGHT(-398, 85, -454, 158, 14, 3200),
    WATER(-414, 65, -448, 156, 2, 8400),
    REFRACTION(640, 199, -10, 0, 40, 4400),
    SUNRISE(-365, 65, -434, -80, 4, 23700),
    SUNSET(-372, 66, -424, 104, 4, 11950),
    NIGHT(-414, 65, -448, 156, 2, 17800),
    MILKY(6, 64, -76, -78, -14, 17800),
    BULGE(6, 64, -76, -80, -31, 17800),
    STARPAN(6, 64, -76, -96, -18, 17800, new Sweep(0, 0, 0, 32, -9)),
    STARCLOCK(6, 64, -76, -80, -24, 17800),
    POLE(-367, 117, -514, 63, -69, 18000),
    STARCREST(5554, 217, 4034, -99, -19, 17800),
    STARSOUND(-910, 63.8, -1186, -90, -14, 17650),
    MOUNTAIN(-367, 117, -514, 152, 1, 2100),
    FOREST(-444, 81, -462, 115, -4, 9600),
    PLAINS(-340, 77, -475, 119, 8, 3800),
    CAVE(-366, -23, -470, -95, 20, 6000),
    WINDOW(2100),
    DARK(18000),
    TORCH(18000),
    REMOVED(18000),
    RAIN(-414, 65, -448, 156, 2, 8400),
    MOTION(-414, 65, -448, 134, 2, 8400),
    SHORE(-402, 64, -366, 110, 3, 11935),
    SHOREPAN(-402, 64, -366, 94, 3, 11935),
    EDIT(18000),
    PASSAGE(-334, 74.6, -456, 0, 6, 2100),
    SWITCH(18000),
    TORCH_BREAK(-331.5, 74, -462.5, 0, 0, 18000),
    ACTORS(-332,74,-464,0,14,18000),
    ACTORS_PAN(-332,74,-464,0,14,18000,new Sweep(0,0,0,92,13)),
    ACTORS_REVERSE(-332,74,-464,180,14,18000),
    ACTORS_CLEAR(-332,74,-464,0,14,18000),
    HAND_WALK(-398, 104, -454, 180, 17, 3200),
    HAND_SPYGLASS(-398, 104, -454, 158, 14, 3200),
    HAND_DISTANT(1000000, 195, -1000000, 158, 14, 3200),
    HAND_EMPTY(-332,74,-464,0,14,18000),
    HAND_TORCH(-332,74,-464,0,14,18000),
    HAND_SOUL(-332,74,-464,0,14,18000),
    HAND_PAIR(-332,74,-464,0,14,18000),
    HAND_PLACED(-332,74,-464,0,14,18000),
    HAND_BACK(-332,74,-462,0,14,18000),
    HAND_THIRD(-332,74,-462,0,14,18000),
    HAND_FRONT(-332,74,-462,0,-10,18000),
    HAND_POOL(-332,74,-464,0,23,18000),
    HAND_GLASS(-332,74,-464,0,14,18000),
    HAND_WALL(-332,74,-464,0,14,18000),
    HAND_SWAP(-332,74,-464,0,14,18000),
    UNDERWATER(6, 56, -76, -78, -9, 6000),
    NETHER(0, 65, 0, 30, 5, 6000),
    END(52, 87, 22, 111, 6, 6000),
    LOD_LOOKBACK(-14, 157, -454, 90, 25, 3200),
    LOD_RETURN(-398, 157, -454, 90, 25, 3200),
    FLIGHT(-418, 96, -478, -56, 17, 3000),
    OCEAN(6, 64, -76, -78, 3, 23500),

    // Complementary underwater views towards and across the refracted beam.
    MOORINGS(916, 55, 942, 88, -27, 8330),
    SUNVEIL(1103, 47, -1579, -87, -29, 2840),
    BLUEFIELD(1088, 45, -1598, -67, -17, 3960),
    CORALCROWN(1018, 41.5, -1650, 108, -20, 8460),
    TRENCH(15, 51, -78, -95, -16, 2520),
    SUBFOREST(7, 54, -75, -76, -18, 3350),
    RIPARIAN(-414, 51, -448, 121, -29, 8470),
    BLUEPASS(1103, 47, -1579, -94, -29, 2840, new Sweep(-4, 5, 2, 53, -15)),
    SUNKELP(15, 52, -78, 107, -34, 8950, new Sweep(-5, 2, 0, 33, 19)),
    PONTOON(916, 56, 942, 112, -20, 8330, new Sweep(-3, 2, -2, -43, -23)),
    SNELL(7, 55, -75, -90, -70, 4700),
    KELP(15, 53, -78, 117, -20, 3600),
    SEABED(9, 55, -74, -108, 35, 4250),
    BLUEHOUR(6, 57, -76, -82, -32, 23700),
    MOONPOOL(7, 56, -75, -78, -67, 17700),
    PIERLIGHT(916, 59, 941, 94, -21, 13500),
    REEDS(-414, 59, -448, 155, -16, 4250),
    REEF(1088, 55, -1600, 0, 14, 4300),
    FAN(1019, 40.5, -1652, 105, -7, 3050),
    CORAL(1008, 39.5, -1654, 83, 5, 4680),
    ATOLL(1088, 42.8, -1586, 0, 3, 5100),
    SHOAL(1102, 42.8, -1579, -23, 6, 3250),
    // The 26.3 near plane is 5 cm ahead. Observe either side of the
    // source surface including rays that cross before raster clipping.
    AIRLINE(8, 61.274, -76, -90, 1, 4400),
    WATERLINE(8, 61.254, -76, -90, 1, 4400),
    SURFACING(8, 61.248, -76, -90, -65, 4400),
    SUBMERGING(8, 61.278, -76, -90, 48, 4400),
    DIVE(7, 64, -75, -91, 20, 4400),

    // Scouted via seed 57 base terrain columns and structure bounds.
    HEADLAND(-1471, 65, -2945, -71, -7, 23880),
    LAGOON(-3655, 64, -124, 102, 0, 12300),
    FEN(-4216, 63.1, -3681, -93, 0, 23650),
    COPPER(1546, 63.7, 1656, 67, 0, 11700),
    SHAFTS(-3914, 66.8, -3803, -94, -12, 630),
    BLOSSOM(-1755, 102.5, -522, -126, -7, 9850),
    BLUETS(2362, 102.8, 715, -73, 5, 9200),
    BAMBOO(1944, 100.5, -1080, 112, -14, 10850),
    BELLS(-1857, 112, -419, -122, 17, 23870),
    CIRQUE(5554, 217, 4034, -138, 1, 10820),
    VAULT(2582, -47, 3011, 162, 12, 6000),
    VENT(-1294, -52, -328, -172, 15, 6000),
    CRUCIBLE(-5358, 185.2, -373, 0, 9, 18000),
    FURNACE(-5358, 185.2, -373, 0, 9, 18000),
    FOUNDRY(-5358, 185.2, -373, 0, 9, 18000),
    CAPPED(-5358, 185.2, -373, 0, 9, 18000),
    ARCADES(793, 47, -755, 48, 3, 6000),
    CRIMSON(513, 38, -200, 115, 1, 6000),
    WARPED(442, 38, -641, 22, 6, 6000),
    AERIE(1358, 119, -1780, -173, 3, 6000),

    // Natural light sources, changes of biome and open horizons in the other dimensions.
    FOSSIL(141, 86, -155, 60, 24, 6000),
    RIBS(234, 70, -717, 175, -20, 6000),
    SOULFLAME(264, 46, -834, -150, 15, 6000),
    EMBERS(174, 98, -133, 145, 18, 6000),
    HYPHAE(683, 78, -484, 96, -17, 6000),
    CANOPY(643, 65, -281, -79, 5, 6000),
    WEEPING(582, 66, -790, -17, -25, 6000),
    ROOTS(-109, 84, 60, 39, 1, 6000),
    FUNGUS(574, 85, -799, 134, -19, 6000),
    DELTA(433, 64, -67, -100, 10, 6000),
    BASALT(458, 71, -80, -13, 17, 6000),
    BONES(716, 43, -18, -167, 25, 6000),
    RITUAL(711, 42, -21, -91, 16, 6000),
    SKULL(815, 68, -337, -170, 25, 6000),
    REMNANT(815, 93, -398, 85, -7, 6000),
    BRAZIER(113, 68, -579, 51, 10, 6000),
    ASHFALL(680, 40, -54, 7, 23, 6000),

    // Straight-line camera tracks in unmodified parts of the saved world.
    TRESTLE(805, 50, -757, 29, 9, 6000, new Sweep(-39, -9, 5, 40, -8)),
    TURQUOISE(686, 77, -481.5, 104, -13, 6000, new Sweep(-3.7, 0.7, -2.7, 12, -9)),
    ARTERIES(581.3, 66.5, -791.3, -18, -22, 6000, new Sweep(3.7, 0.5, 0, 36, -12)),
    OSSUARY(716, 42, -18, -167, 26, 6000, new Sweep(-4.75, -0.55, -1.6, 61, -12)),
    CHASM(453, 40, -646, 1, 10, 6000, new Sweep(-27, -3, 6, 56, -3)),

    // View the same spires and city from above, below, and across a void.
    OUTLIER(-226, 126, -38, -80, 12, 6000),
    UNDERHANG(-184, 22, 61, -110, -18, 6000),
    KEEL(1502, 17, -1794, 116, -16, 6000),
    LOOKOUT(1110, 118, -1987, -64, 6, 6000),
    ARCHIPELAGO(1372, 301, -2110, -19, 39, 6000),
    FARPORT(1682, 115, -1842, 80, 9, 6000),
    CHORUS(1566, 68, -1699, 61, -15, 6000),
    FLOWER(1398, 72, -1925, -121, -6, 6000),
    BELFRY(1384, 90, -1884, 64, 23, 6000),
    RODS(1364, 87, -1863, -60, 14, 6000),
    SHIP(1298, 84, -1858, -88, -17, 6000),
    ORBIT(1400, 156, -1772, -84, -15, 6000),
    VOIDSEA(1415, 82, -1798, -112, 18, 6000),

    // Inspect both hemispheres and each side of the disk in open sky.
    LENS(1376, 210, -1770, -90, -18, 6000),
    HALO(1376, 210, -1770, -62, -8, 6000),
    RINGS(1376, 210, -1770, -13, -3, 6000),
    POLAR(1376, 210, -1770, 135, -59, 6000),
    BEYOND(1376, 210, -1770, 89, 17, 6000),
    CITADEL(1302, 81, -1886, -62, -12, 6000),
    PROW(1298, 99, -1833, -99, -6, 6000),
    GULF(1427, 64, -1812, -108, 12, 6000),
    LIMB(1440, 109, -1880, -43, 3, 6000),
    ECLIPSE(1376, 210, -1770, -104, -23, 6000, new Sweep(0, 0, 0, 38, 12)),
    FLYBY(1302, 81, -1886, -62, -12, 6000, new Sweep(10, 14, 17, -17, 5)),

    // A tripod time lapse, then ordinary movement at several points in the orbit.
    TRANSIT(1302, 81, -1886, -72, -13, 6000, new Sweep(0, 0, 0, 0, 0)),
    CROSSPLANE(1376, 210, -1770, -33, -2, 6000, new Sweep(0, 0, 0, 0, 0)),
    DESCENT(1415, 82, -1798, -112, 18, 6000, new Sweep(18, -16, -4, 17, -8)),
    SPORES(1566, 68, -1699, -26, -13, 6000, new Sweep(4, 5, 4, -19, 5)),
    SPIRES(-48, 77, -36, -53, -19, 6000, new Sweep(9, 9, -7, -10, 7)),
    OGEE(1384, 90, -1884, 64, 23, 6000, new Sweep(-2, 6, -4, -8, 12)),

    // Views into the observed chart, including the ring boundary at X = -896.
    RIDGE(-1506, 73, -1118, -90, -5, 23970),
    CREST(-1050, 69, -982, 88, -5, 11840),
    UPLAND(-1182, 135, -904, -83, 11, 1680),
    EAGLE(-348, 256, -905, 98, 19, 9350),
    SOUND(-910, 63.8, -1186, -90, 1, 23970),
    SOUND_DAY(-910, 63.8, -1186, -90, 1, 2380),
    CROSSING(-926, 118, -1186, -81, 16, 2200),
    // Straddle one region hand-off on that route with 2 mm of parallax.
    SEAM_W(-896.501,112.1,-1181.575,-74.60833f,16,2200),
    SEAM_E(-896.499,112.1,-1181.575,-74.60833f,16,2200),

    // Same horizontal position at the base, inside and above the cloud layer.
    CLOUD_BASE(-402, 938, -366, 111, -7, 10750),
    CLOUD_DECK(-402, 1180, -366, 111, 8, 10750),
    CLOUD_TOP(-402, 2190, -366, 111, 18, 10750),
    CLOUD_GLIDE(-402, 1110, -366, 111, 5, 10750),
    PASTURE(2362, 88.65, 683, 0, 15, 2200),
    STROLL(2362, 88.65, 683, 0, 15, 2200),
    LAMPLIGHT(2362, 88.15, 684, 0, 15, 17400),
    BACKLIGHT(-444, 81, -462, 103, -13, 11200),
    SUNPATH(-402, 64, -366, 106, 0, 12370),

    // Seed 57, a sheltered river inlet in the taiga far from the original sites.
    PRISM(903, 65.9, 930, -6, 14, 1520),
    GLAZE(904, 65.6, 936, -90, 9, 570),
    BAFFLE(903, 65.9, 930, -6, 14, 18000),
    APERTURE(903, 65.9, 930, -6, 14, 18000),
    CABIN(922, 64, 943, 108, -4, 13100),
    GLIDE(922, 64.5, 931, 90, 37, 13100),
    RAINWALK(914, 65.2, 946, 138, 18, 9200, new Sweep(-1.6, -.6, -4, -36, 2)),
    LANTERNS(915, 62.66, 945, 124, 25, 12370, new Sweep(-1.2, .35, -2, -15, -19)),
    STILLRAIN(913, 64.7, 944, 137, 26, 10100),
    CLEARDECK(913, 64.7, 944, 137, 26, 10100),
    PORTDAMP(-4032, 65.2, -3656, -90, 12, 1190),
    PUDDLES(-4028, 63.87, -3657, -86, 7, 12170),
    COBBLES(-4031, 64.12, -3651, -92, 5, 13100),
    FOIL(-4027, 64.05, -3654, -82, 10, 1120),
    PAVEMENT(-4028, 63.9, -3657, -75, 6, 12370, new Sweep(1.4, .35, 2.2, -28, 3)),
    BOARDS(910, 64.08, 942, 176, 6, 12400),
    CLOUDDAWN(-402, 96, -366, -72, -16, 23870),
    CLOUDDUSK(-402, 104, -366, 107, -17, 12200),
    RIDGELIGHT(-1471, 90, -2945, -79, -10, 23380),
    HIGHNOON(-402, 320, -366, -68, -18, 4550),
    // Same observer and sky clock across renderers. Cloud height is never
    // derived from the camera, even in the vertical traverse.
    CLOUD_PLAIN(-367, 78.25, -514, 110, -48, 3800),
    CLOUD_UP(-402, 92, -366, -50, -55, 3800),
    CLOUD_TOWER(-402, 150, -366, 136, -12, 9250),
    CLOUD_MEADOW(-188, 76.1, -108, 66, -23, 3800),
    CLOUD_FIELD(-572, 71.1, -120, 36, -25, 3800),
    CLOUD_SHAFTS(-188, 76.1, -108, 86, -15, 11040),
    CLOUD_SUNBREAK(-188, 76.1, -108, 92, -9, 12000),
    CLOUD_FIRSTLIGHT(-644, 71.1, -84, -90, -12, 620),
    CLOUD_SUNBEAMS(-572, 71.1, -120, 81, -14, 11040),
    CLOUD_HORIZON(264, 64.3, 50, 85, -8, 11380),
    CLOUD_ESTUARY(-1788, 64.1, -976, -156, 1, 2300),
    CLOUD_MIRROR(36, 64.1, -216, 84, 1, 10980),
    CLOUD_POND(-797, 64.1, -1187, 96, -2, 10980),
    CLOUD_CAST(-596, 105, -76, 144, 18, 10700),
    CLOUD_GRAZE(-222, 105, -8, 144, 18, 3800),
    CLOUD_TURN(-188, 76.1, -108, -116, -39, 3800, new Sweep(0, 0, 0, 124, 19)),
    CLOUD_ICE_PAN(-292, 3380, -4422, 68, -22, 2200, new Sweep(0, 0, 0, 66, -28)),
    CLOUD_ICE_RISE(-960, 5214, -5198, 26, -27, 7800, new Sweep(-120, 580, 240, 15, 61)),
    CLOUD_ICE_CROSS(-909, 5362, -5158, 61, 0, 12160, new Sweep(-220, 284, 160, 0, 0)),
    CLOUD_FOOT(-402, 245, -366, 111, -20, 8900),
    CLOUD_SIDE(-402, 455, -366, 111, -4, 8900),
    CLOUD_LOFT(-402, 805, -366, 111, 27, 8900),
    CLOUD_CREST(-312, 247.3, -916, 84, 7, 2100),
    CLOUD_SADDLE(-147, 153, -832, 117, -12, 2100),
    CLOUD_SHADOW(-310, 316, -916, 79, 41, 4400),
    CLOUD_SNOW(-2175, 192, -736, -92, 5, 9580),
    CLOUD_LAKE(-419, 65, -327, 133, -4, 10850),
    CLOUD_INLET(112, 65.1, -38, 113, 2, 10850),
    CLOUD_ABUT(-402, 631, -366, 129, -7, 1800),
    CLOUD_HEIGHT(-402, 1034, -366, 118, 15, 2280),
    CLOUD_CANOPY(-402, 1680, -366, 101, 22, 9100),
    // Optional camera bank for worlds with tall terrain. The terrain
    // generator is selected by the test instance, never by the renderer.
    CLOUD_SHELF(91, 872, -4150, 35, -7, 2300),
    CLOUD_SPIRE(-290, 1270, -4455, 109, 3, 8240),
    // Compare the same turret from afternoon through sunset. Keep the
    // exposure, camera and wind phase unchanged across the series.
    CLOUD_SUNGOLD(-290, 1270, -4455, 109, 3, 12120),
    CLOUD_EMBER(-290, 1270, -4455, 109, 3, 12560),
    CLOUD_SUNDOWN(-290, 1270, -4455, 109, 3, 12840),
    CLOUD_WARMFRONT(-772, 865, -3206, -76, -10, 23560),
    CLOUD_GILT(91, 872, -4150, 35, -7, 12320),
    CLOUD_LASTLIGHT(-627, 962, -3799, 118, -7, 12510),
    CLOUD_STORMBREAK(91, 872, -4150, 56, -18, 12290),
    CLOUD_ANVIL(-772, 865, -3206, 115, -14, 2500),
    CLOUD_ANVILRAIN(-772, 865, -3206, 115, -14, 2500),
    CLOUD_INCUS(-290, 1270, -4455, 154, -6, 8240),
    CLOUD_FLANKING(-290, 1270, -4455, 178, -3, 8240),
    CLOUD_CAP(-292, 1265, -4422, -34, -1, 2200),
    CLOUD_OUTFLOW(-772, 865, -3206, -85, -18, 2500),
    CLOUD_WINDSHEAR(-772, 865, -3206, -76, -10, 2500),
    CLOUD_TEMPESTCLEAR(91, 872, -4150, 56, -18, 2300),
    CLOUD_TEMPESTRAIN(91, 872, -4150, 56, -18, 2300),
    CLOUD_SHEAR(-772, 865, -3206, -142, -19, 2500),
    CLOUD_SHEARRAIN(-772, 865, -3206, -142, -19, 2500),
    CLOUD_SHEARSTORM(-772, 865, -3206, -142, -19, 2500),
    CLOUD_TEMPEST(91, 872, -4150, 56, -18, 2300),
    CLOUD_RAINPEAK(380, 1264, -4838, 41, -8, 2200),
    CLOUD_ALPINESIDE(380, 1264, -4838, 124, -6, 2300),
    CLOUD_UPPER(380, 1264, -4838, 95, 0, 2300),
    CLOUD_STRATA(380, 1900, -4838, 42, 39, 2200, new Sweep(-240, -140, 275, -15, 5)),
    CLOUD_PLUNGE(-290, 5000, -4455, -105, 89, 8240, new Sweep(-230, -615, 90, 9, -12)),
    CLOUD_REENTRY(-650, 1250, -3521, 44, 52, 8240, new Sweep(-120, -845, 315, -22, -13)),
    CLOUD_ISLANDS(-292, 1840, -4422, 23, 43, 2200),
    CLOUD_WALL(-292, 1265, -4422, 96, -33, 2200),
    // Clear of the large cumulus volumes for ice-layer inspection.
    CLOUD_ICE_LOOK(-292, 3380, -4422, 96, -33, 2200),
    CLOUD_ICE_SUNSET(-292, 3380, -4422, 101, -17, 12020),
    CLOUD_ICE_CEILING(-292, 4120, -4422, -21, -79, 7100),
    CLOUD_ICE_SLANT(-292, 5370, -4422, -85, -5, 23150),
    CLOUD_ICE_OVER(-292, 6830, -4422, 160, 25, 3800),
    CLOUD_CROWN(-772, 865, -3206, 144, -28, 2500),
    CLOUD_RAMPART(380, 1264, -4838, -72, -26, 9410),
    CLOUD_WESTRIDGE(380, 1264, -4838, 84, -9, 2300),
    CLOUD_LEDGE(188, 760, -3846, 120, -33, 2100),
    CLOUD_PIERCE(-423, 856, -3310, -137, -10, 8240, new Sweep(479, 54, -388, 22, -8)),
    CLOUD_CLIMB(-932, 132, -3366, -160, -48, 8240, new Sweep(305, 830, -433, 42, 53)),
    // Match the first pose of the climb, first frozen, then advecting.
    CLOUD_HOVER_LOCK(-772, 145, -3206, -147, -31, 8240),
    CLOUD_HOVER(-772, 145, -3206, -147, -31, 8240),
    CLOUD_RISE(-772, 145, -3206, -147, -31, 8240, new Sweep(120, 850, -315, 22, 41)),
    CLOUD_FJORD(-772, 408, -3206, -146, -13, 8240),
    CLOUD_CHANNEL(-772, 69, -3206, -146, -10, 8240),
    CLOUD_DISTANT(-772, 455, -3206, -146, -12, 2740),
    CLOUD_ALPINE(380, 1264, -4838, 39, 15, 2200),
    CLOUD_MASSIF(188, 760, -3846, 132, -9, 8240),
    CLOUD_ICECAP(-292, 1265, -4422, -38, 13, 2560),
    CLOUD_BASIN(-420, 364, -3980, -163, -35, 8240),
    CLOUD_RIDGE(-290, 1270, -4455, -40, 20, 8240),
    CLOUD_VALE(120, 740, -3740, 145, -9, 2300),
    CLOUD_WALK(-685, 117.1, -3539, 32, -28, 8240),
    CLOUD_BAY(-612, 64.1, -3078, 124, -11, 10980),
    CLOUD_FIRTH(-292, 64.1, -3910, 53, -11, 10980),
    // Identical camera and exposure under three solar directions.
    CLOUD_FORM(-402, 310, -366, 90, -18, 2200),
    CLOUD_MODEL(-402, 310, -366, 90, -18, 6100),
    CLOUD_GLOW(-402, 310, -366, 90, -18, 10850),
    CLOUD_FLANK(-1690, 310, -1654, 0, -18, 2200),
    CLOUD_PLAN(-1690, 1980, -366, 90, 89, 2200),
    CLOUD_CORONA(188, 760, -3846, 106, -19, 10980),
    CLOUD_AFTERGLOW(91, 872, -4150, 105, -15, 12160),
    CLOUD_CRAG(91, 872, -4150, 131, -10, 2300),
    CLOUD_REVERSE(-402, 205, -366, -69, -17, 9090),
    CLOUD_WATER(-1471, 66, -2945, -80, 2, 1560),
    CLOUD_GRAY(-402, 122, -366, 90, -23, 3600),
    CLOUD_THUNDER(-402, 122, -366, -90, -22, 2500),
    CLOUD_ASCENT(-402, 145, -366, 105, -34, 8900, new Sweep(-200, 710, -60, 8, 61)),
    CLOUD_DRIFT(-155, 186, -849, 115, -4, 2100, new Sweep(-112, 38, -38, 0, -4)),
    // Control clips isolate temporal jitter, then wind, then weather.
    CLOUD_LOCK(-402, 122, -366, -90, -22, 2500),
    CLOUD_STEADY(-402, 122, -366, -90, -22, 2500),
    CLOUD_FRONT(-402, 122, -366, -90, -22, 2500),
    CLOUD_RIM(-402, 122, -366, -90, -28, 1550),
    CLOUD_PAN(-402, 122, -366, -94, -28, 1550, new Sweep(0, 0, 0, 8, 0)),
    CLOUD_FACE(-402, 122, -366, 90, -18, 1550),
    CLOUD_ICE(-88148, 4030, 210003, 90, -48, 10900),
    CLOUD_NOON(-402, 122, -366, -80, -43, 5700),
    CLOUD_OVER(-402, 3280, -366, -80, 39, 3200),
    CLOUD_WEST(-402, 122, -366, 93, -24, 10850),
    CLOUD_RAIN(-402, 122, -366, -90, -22, 2500),
    CLOUD_BANDS(780, 154, 1030, -38, -44, 1900),
    CLOUD_ABOVE(-402, 4250, -366, 106, 26, 5120),
    CLOUD_SEA(-1471, 66, -2945, -71, -16, 1310),
    CLOUD_BLUE(-402, 126, -366, 85, -32, 13180),
    CLOUD_MOON(6, 82, -76, -79, -23, 13850),
    GALE(6, 64, -76, -78, -4, 730),
    AFTERGLOW(-402, 113, -366, 105, -9, 12700),
    CROWN(-402, 2780, -366, 94, 13, 11700),
    CLOUDPASS(-402, 1410, -366, 111, 12, 11600, new Sweep(37, 14, 21, 22, -13)),
    LIGHTBREAK(-3914, 66.8, -3803, -105, -12, 630, new Sweep(5, 2.25, 0, 25, 6)),
    RAINDECK(914, 65.5, 946, 145, 8, 8800),
    RIPPLES(915, 62.64, 945, 118, 22, 12970),
    RAINSHINE(915, 62.7, 945, 118, 22, 10450),
    SCUD(6, 62.7, -76, -78, 8, 670),
    RAINLIGHT(912, 62.35, 940, 112, 21, 12750),
    SNOWFALL(5554, 217, 4034, -138, 1, 10820),
    STORM(922, 64, 943, 108, -4, 13100),
    SHELTER(903, 65.9, 930, -6, 14, 1520),
    PINES(780, 80, 1030, -98, -6, 600),
    GROVE(795, 79, 1025, -82, -8, 670),
    DUSK(899, 86, 919, 109, -14, 12970),

    // Rain and matched material controls on the same pier.
    METALS(-4032, 65.2, -3656, -90, 12, 9800),
    POLISH(-4031, 64.75, -3655, -89, 8, 1190),
    PORTICO(-4032, 65.2, -3656, -90, 12, 1190),
    DOWNPOUR(-4032, 65.2, -3656, -90, 12, 1190),
    EAVES(-4032, 65.2, -3656, -90, 12, 1190),
    AWNING(-4032, 65.1, -3662, -73, 9, 1190),
    EMBER(-4031, 64.75, -3655, -89, 8, 16600),
    PAN_METAL(-4031, 64.75, -3659, -71, 8, 1190),

    // Deterministic accelerated sun tracks. Only the test client changes
    // the extracted light angle, leaving the world clock at the listed tick.
    DAWN_SCAN(6, 64, -76, -78, 3, 23500),
    DUSK_SCAN(-402, 64, -366, 110, 3, 12370);

    final double x, y, z;
    final float yaw, pitch;
    final int time;
    final Sweep sweep;

    record Sweep(double dx, double dy, double dz, float yaw, float pitch) {}

    Scene(double x, double y, double z, float yaw, float pitch, int time) {
        this(x,y,z,yaw,pitch,time,null);
    }

    Scene(double x, double y, double z, float yaw, float pitch, int time, Sweep sweep) {
        this.sweep = sweep;
        this.x = x + 0.5;
        this.y = y;
        this.z = z + 0.5;
        this.yaw = yaw;
        this.pitch = pitch;
        this.time = time;
    }

    Scene(int time) {
        this(-332, 74.8, -465, 0, 5, time);
    }

    float offset(int frame) {
        // All offsets apply to the requested fixed simulation time. TRANSIT
        // alone advances the simulation at 30x. Other sweeps sample at 60 Hz.
        return switch (this) {
            case CLOUD_LOCK, CLOUD_HOVER_LOCK -> 0;
            case TRANSIT -> 100 + .5f * frame;
            case CROSSPLANE -> 733.5f + frame / 60f;
            case SPORES -> 104 + frame / 60f;
            case SPIRES -> 387 + frame / 60f;
            default -> frame / 60f;
        };
    }

    boolean needsLakeHouse() {
        return switch (this) {
            case BOARDS, PIERLIGHT, MOORINGS, PONTOON, RAINWALK, LANTERNS, STILLRAIN, CLEARDECK, PRISM, GLAZE, BAFFLE, APERTURE, CABIN, GLIDE, RAINDECK, RIPPLES, RAINSHINE, RAINLIGHT, STORM, SHELTER -> true;
            default -> false;
        };
    }

    int lavaRadius() {
        return switch (this) {
            case CRUCIBLE -> 0;
            case FURNACE -> 1;
            case FOUNDRY, CAPPED -> 4;
            default -> -1;
        };
    }

    boolean pasture() {
        return this == PASTURE || this == STROLL || this == LAMPLIGHT;
    }

    boolean pier() {
        return switch (this) {
            case PUDDLES, COBBLES, FOIL, PAVEMENT, METALS, PORTDAMP, POLISH, PORTICO, DOWNPOUR, EAVES, AWNING, EMBER, PAN_METAL -> true;
            default -> false;
        };
    }

    boolean thundering() {
        return this==CLOUD_THUNDER || this==CLOUD_TEMPEST || this==CLOUD_SHEARSTORM;
    }

    boolean raining() {
        return switch (this) {
            case PUDDLES, COBBLES, FOIL, PAVEMENT, BOARDS, RAIN, RAINWALK, LANTERNS, STILLRAIN, GALE, CLOUD_RAIN, CLOUD_THUNDER, CLOUD_TEMPEST, CLOUD_TEMPESTRAIN, CLOUD_ANVILRAIN, CLOUD_SHEARRAIN, CLOUD_SHEARSTORM, CLOUD_RAINPEAK, RAINDECK, RIPPLES, RAINSHINE, RAINLIGHT, STORM, SHELTER, DOWNPOUR, EAVES, AWNING, SNOWFALL, SCUD -> true;
            default -> false;
        };
    }

    ResourceKey<Level> dimension() {
        return switch (this) {
            case NETHER, ARCADES, CRIMSON, WARPED, FOSSIL, RIBS, SOULFLAME, EMBERS,
                 HYPHAE, CANOPY, WEEPING, ROOTS, FUNGUS, DELTA, BASALT,
                 BONES, RITUAL, SKULL, REMNANT, BRAZIER, ASHFALL,
                 TRESTLE, TURQUOISE, ARTERIES, OSSUARY, CHASM -> Level.NETHER;
            case END, AERIE, OUTLIER, UNDERHANG, KEEL, LOOKOUT, ARCHIPELAGO, FARPORT, CHORUS, FLOWER, BELFRY, RODS, SHIP, ORBIT, VOIDSEA,
                 LENS, HALO, RINGS, POLAR, BEYOND, CITADEL, PROW, GULF, LIMB, ECLIPSE, FLYBY,
                 TRANSIT, CROSSPLANE, DESCENT, SPORES, SPIRES, OGEE -> Level.END;
            default -> Level.OVERWORLD;
        };
    }

    boolean held() { return name().startsWith("HAND_"); }

    void prepare(MinecraftServer server, UUID id, net.minecraft.world.phys.Vec3 target) {
        ServerLevel level = server.overworld();
        var player = server.getPlayerList().getPlayer(id);
        if (player == null || level.getSeed() != Capture.SEED ||
            !server.getWorldData().getLevelName().equals(Capture.WORLD)) {
            throw new IllegalStateException("Unexpected scene world");
        }
        if (Boolean.getBoolean("voxel.scoutMountains")) scoutMountains(level, target);
        var rules = level.getGameRules();
        rules.set(GameRules.SPAWN_MOBS, false, server);
        rules.set(GameRules.RANDOM_TICK_SPEED, 0, server);
        rules.set(GameRules.SPECTATORS_GENERATE_CHUNKS, true, server);
        var clock = server.registryAccess().lookupOrThrow(Registries.WORLD_CLOCK).getOrThrow(WorldClocks.OVERWORLD);
        server.clockManager().setPaused(clock, !Boolean.getBoolean("voxel.clock"));
        server.clockManager().setTotalTicks(clock, time);
        server.setWeatherParameters(raining() ? 0 : 100000, 100000, raining(), thundering());
        player.setGameMode(this==HAND_WALK ? GameType.SURVIVAL : this == TORCH_BREAK || held() ? GameType.CREATIVE : GameType.SPECTATOR);
        if (this == TORCH_BREAK || held()) {
            player.setItemInHand(InteractionHand.MAIN_HAND, ItemStack.EMPTY);
            player.setItemInHand(InteractionHand.OFF_HAND, ItemStack.EMPTY);
        }
        boolean models=this==ACTORS || this==ACTORS_PAN || this==ACTORS_REVERSE;
        if (!models) clearActors(level);
        if (held()) setupHands(level, player);
        player.teleportTo(server.getLevel(dimension()), target.x, target.y, target.z, Set.of(), yaw, pitch, true);
        switch (this) {
            case WINDOW, DARK, REMOVED, EDIT, PASSAGE, SWITCH -> lodge(level, false);
            case TORCH, TORCH_BREAK -> lodge(level, true);
            case ACTORS, ACTORS_PAN, ACTORS_REVERSE -> actors(level);
            case ACTORS_CLEAR -> lodge(level,true);
            case CAVE -> {
                set(level, new BlockPos(-356, -27, -474), SHROOMLIGHT);
                set(level, new BlockPos(-351, -22, -469), SEA_LANTERN);
            }
        }
    }

    // Query a dedicated test world's generator, without requesting chunks.
    // This estimates heights only. Inspect the actual streamed terrain
    // when placing the final camera. No mod is required by this probe.
    private static void scoutMountains(ServerLevel level, net.minecraft.world.phys.Vec3 target) {
        var source = level.getChunkSource();
        var generator = source.getGenerator();
        var state = source.randomState();
        int step = Math.clamp(Integer.getInteger("voxel.scoutStep", 192), 4, 2048);
        int x0 = Integer.getInteger("voxel.scoutX", (int)target.x);
        int z0 = Integer.getInteger("voxel.scoutZ", (int)target.z);
        int radius = Math.clamp(Integer.getInteger("voxel.scoutRadius", 16), 1, 48);
        var log = com.mojang.logging.LogUtils.getLogger();
        log.info("Scouting terrain at {}, {} stride {} minY {} height {}", x0, z0, step, level.getMinY(), level.getHeight());
        for (int j=-radius;j<=radius;j++) {
            int z=z0+j*step;
            var line = new StringBuilder();
            for (int i=-radius;i<=radius;i++) {
                int h=generator.getBaseHeight(x0+i*step,z,
                        net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE_WG,level,state);
                line.append(' ').append(h);
            }
            log.info("Elevation {}{}",z,line);
        }
    }

    // Identical glazing, bare white control, fine silhouettes and emitters.
    // Build only after the nearby spectator's chunks have arrived.
    static void optics(ServerLevel level) {
        Block[] panes = {STAINED_GLASS.blue(), STAINED_GLASS.lightBlue(), STAINED_GLASS.cyan(),
                TINTED_GLASS, GLASS, AIR};
        for (int x = -24; x < 24; x++) {
            for (int y = 194; y < 207; y++) {
                set(level, new BlockPos(x, y, 2), CONCRETE.white());
                set(level, new BlockPos(x, y, 0), panes[(x + 24) / 8]);
            }
            for (int y = 207; y < 215; y++) {
                set(level, new BlockPos(x, y, 2), CONCRETE.black());
                if (x % 2 == 0 && y < 214) set(level, new BlockPos(x, y, 0), END_ROD);
                if (x % 2 != 0 && y < 211) set(level, new BlockPos(x, y, 0), OAK_FENCE);
            }
            for (int z = -24; z <= 24; z++) {
                set(level, new BlockPos(x, 191, z), STONE);
                set(level, new BlockPos(x, 192, z), SAND);
            }
        }
    }

    // A raised beam should cast a detached shadow, with sunlight under
    // the span. The adjacent glass and fence test tint and partial shapes.
    private static final BlockPos COURTYARD = new BlockPos(240, 192, -32);

    boolean courtyardReady(Level level) {
        Block expected = this==SHADE_OPEN ? AIR : STONE_BRICKS;
        for (int z=-3; z<=3; z++) for (int x=-11; x<=-9; x++)
            if (!level.getBlockState(COURTYARD.offset(x, 8, z)).is(expected)) return false;
        return true;
    }

    void courtyard(ServerLevel level) {
        BlockPos origin = COURTYARD;
        for (int x=-18; x<=18; x++) for (int z=-12; z<=12; z++)
            set(level, origin.offset(x, 0, z), SMOOTH_QUARTZ);
        for (int z=-8; z<=8; z++) {
            Block roof = this==SHADE_OPEN && Math.abs(z)<=3 ? AIR : STONE_BRICKS;
            for (int x=-11; x<=-9; x++) set(level, origin.offset(x, 8, z), roof);
            for (int x=-2; x<=0; x++) set(level, origin.offset(x, 6, z), STAINED_GLASS.blue());
            if (Math.abs(z)==8) for (int y=1; y<=7; y++)
                set(level, origin.offset(-10, y, z), STONE_BRICKS);
            if ((z&1)==0) for (int y=1; y<=4; y++) set(level, origin.offset(7, y, z), OAK_FENCE);
        }
    }

    static void cone(ServerLevel level) {
        BlockPos origin = new BlockPos(331, 192, -32);
        for (int z=-13; z<=13; z++) for (int x=-13; x<=38; x++) {
            set(level, origin.offset(x, 0, z), SMOOTH_QUARTZ);
            int height = 18-(int)Math.round(2*Math.hypot(x,z));
            for (int y=1; y<=height; y++) set(level, origin.offset(x, y, z), STONE);
        }
    }

    static void lamps(ServerLevel level) {
        var base = new BlockPos(496, 192, 0);
        for (int x=-23;x<=23;x++) {
            for (int z=-10;z<=5;z++) set(level,base.offset(x,0,z),SMOOTH_QUARTZ);
            for (int y=1;y<=10;y++) set(level,base.offset(x,y,5),SMOOTH_QUARTZ);
        }
        set(level,base.offset(-14,1,2),Blocks.TORCH);
        for (int y=1;y<=6;y++) for (int x=3;x<=13;x+=2)
            set(level,base.offset(x,y,2),END_ROD);
        for (int y=1;y<=7;y++) for (int x=3;x<=7;x++)
            set(level,base.offset(x,y,0),SMOOTH_QUARTZ);
    }

    // Height-map steps viewed head-on, at an angle and next to metallic pixels.
    void grass(ServerLevel level) {
        for (int x=104; x<=120; x++) for (int z=-46; z<=-28; z++) {
            boolean cut = this==GRASS_FRONT && x>=109 && x<=115 && z>=-41 && z<-38;
            set(level,new BlockPos(x,197,z),DIRT);
            set(level,new BlockPos(x,198,z),cut ? AIR : GRASS_BLOCK);
            boolean tuft = this==GRASS_ORE && x>=106 && x<=118 && z>=-42 && z<=-32 &&
                    (x*3+z*7)%5==0 && (Math.abs(x-112)>1 || z>=-36);
            set(level,new BlockPos(x,199,z),tuft ? SHORT_GRASS : AIR);
        }
        if (this==GRASS_ORE) {
            set(level,new BlockPos(112,199,-38),DIAMOND_ORE);
            set(level,new BlockPos(112,199,-37),Blocks.TNT);
            set(level,new BlockPos(111,199,-38),SCULK_SHRIEKER);
        }
    }

    // The trunk and low canopy hide refracted samples of the striped bed.
    // The same stripes leave the bottom of the frame without an occluder.
    static void refraction(ServerLevel level) {
        var base = new BlockPos(640, 192, 0);
        for (int z=-12;z<=16;z++) for (int x=-16;x<=16;x++) {
            boolean rim = Math.abs(x)==16 || z==-12 || z==16;
            set(level,base.offset(x,0,z), (x+2*z)%5==0 ? PRISMARINE : SANDSTONE);
            for (int y=1;y<=4;y++) set(level,base.offset(x,y,z),rim ? STONE_BRICKS : Blocks.WATER);
        }
        for (int y=1;y<=10;y++) set(level,base.offset(0,y,-6),OAK_LOG);
        for (int x=-3;x<=3;x++) for (int z=-2;z<=2;z++) {
            int r=x*x+z*z;
            if (r>0 && r<=10) set(level,base.offset(x,r>6 ? 6 : 7,z-6),OAK_LEAVES);
        }
    }

    // Fixed dark room. Only the size of a flush lava pool and its lid
    // vary. The observation cells over its centre are clear in all views.
    static final BlockPos BASIN = new BlockPos(-5358, 184, -366);

    void foundry(ServerLevel level) {
        int radius = lavaRadius();
        for (int z = -9; z <= 9; z++) {
            for (int x = -9; x <= 9; x++) {
                int ring = Math.max(Math.abs(x), Math.abs(z));
                for (int y = -1; y <= 13; y++) {
                    Block block = y <= 0 || y == 13 || ring == 9 ? SMOOTH_STONE : AIR;
                    if (y == 0 && ring <= radius) block = LAVA;
                    if (y == 1 && this == CAPPED && ring <= radius) block = SMOOTH_STONE;
                    set(level, BASIN.offset(x,y,z), block);
                }
            }
        }
    }

    // Broad windows, a single-block dividing wall and two colored light sources.
    private static final BlockPos LODGE = new BlockPos(-332, 73, -466);

    static BlockPos torch(boolean soul) {
        return LODGE.offset(soul ? 3 : -3, 2, 7);
    }

    // Force the normal torch animation just before removal so a test run
    // cannot pass by chance when no live flame was randomly selected.
    static void animateTorches(Level level) {
        for (var pos : new BlockPos[]{torch(false), torch(true)}) {
            var state = level.getBlockState(pos);
            state.getBlock().animateTick(state, level, pos, level.getRandom());
        }
    }

    // Test-owned UUIDs allow cleanup even when a rotating shot is followed
    // by a different fixture, or the last run was interrupted.
    private static UUID actorId(int side) {
        return UUID.nameUUIDFromBytes(("scene-cow-"+side).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void clearActors(ServerLevel level) {
        for (int side:new int[]{-1,1}) {
            var old=level.getEntity(actorId(side));
            if (old!=null) old.discard();
        }
    }

    // Two owners sharing a mesh and skin, a chest and a position-only custom callback.
    private static void actors(ServerLevel level) {
        lodge(level,true);
        for (int side:new int[]{-1,1}) {
            UUID id=actorId(side);
            if (level.getEntity(id)==null) {
                var cow=java.util.Objects.requireNonNull(net.minecraft.world.entity.EntityTypes.COW.create(
                        level,net.minecraft.world.entity.EntitySpawnReason.COMMAND));
                cow.setUUID(id);
                cow.setNoAi(true);
                cow.snapTo(-331.5+side*1.45,74,-459.5,180+side*18,0);
                level.addFreshEntity(cow);
            }
        }
        set(level,LODGE.offset(0,1,8),CHEST);
        set(level,LODGE.offset(0,0,4),END_PORTAL);
    }

    // The room remains identical between DARK, TORCH and REMOVED.
    private void setupHands(ServerLevel level, net.minecraft.server.level.ServerPlayer player) {
        if (this == HAND_SPYGLASS || this == HAND_DISTANT || this == HAND_WALK) {
            if (this == HAND_WALK) {
                var at=BlockPos.containing(x,y-1,z);
                for (int n=0;n<24;n++) {
                    for (int side=-4;side<=4;side++) set(level,at.offset(side,0,-n),STONE_BRICKS);
                    if (n%4==0) for (int h=1;h<=4;h++) set(level,at.offset(2,h,-n),STONE_BRICKS);
                }
            }
            set(level, BlockPos.containing(x,y-1,z), STONE_BRICKS);
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(net.minecraft.world.item.Items.SPYGLASS));
            return;
        }
        lodge(level, false);
        if (this != HAND_EMPTY && this != HAND_BACK && this != HAND_SOUL && this != HAND_PLACED)
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Blocks.TORCH));
        if (this == HAND_SOUL || this == HAND_PAIR)
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(SOUL_TORCH));
        if (this == HAND_PLACED) set(level, LODGE.offset(0,1,3), Blocks.TORCH);
        if (this == HAND_WALL || this == HAND_GLASS) {
            Block screen = this == HAND_WALL ? STONE_BRICKS : STAINED_GLASS.blue();
            for (int y=1;y<=3;y++) for (int x=-1;x<=0;x++) set(level,LODGE.offset(x,y,3),screen);
        }
        if (this == HAND_POOL) {
            for (int x=-2;x<=2;x++) for (int z=3;z<=9;z++) for (int y=-1;y<=0;y++)
                set(level, LODGE.offset(x,y,z), Blocks.WATER);
        }
    }

    static void lodge(ServerLevel level, boolean light) {
        for (int z = 0; z <= 11; z++) {
            for (int x = -6; x <= 6; x++) {
                for (int y = -3; y <= 6; y++) {
                    int ax = Math.abs(x);
                    Block b = AIR;
                    if (y < 0) b = STONE_BRICKS;
                    else if (y == 0) b = SPRUCE_PLANKS;
                    else if (y == 6) b = DARK_OAK_PLANKS;
                    else if (z == 0 || z == 11 || ax == 6) {
                        b = OAK_PLANKS;
                        if ((z == 11 && ax <= 4) || (ax == 6 && z >= 4 && z <= 8)) {
                            if (y >= 2 && y <= 4) b = GLASS;
                        }
                        if (z == 11 && (ax == 0 || ax == 5) || ax == 6 && z % 3 == 0) b = SPRUCE_LOG;
                    } else if (y == 5 && z % 3 == 0) b = DARK_OAK_PLANKS;
                    else if (ax == 5 && z <= 5 && y <= 3) b = BOOKSHELF;
                    else if (ax == 3 && z == 7 && y == 1) b = POLISHED_ANDESITE;
                    else if (x == -4 && z == 7 && y <= 4) b = STONE_BRICKS;
                    else if (ax == 3 && z == 7 && y == 2 && light) b = x < 0 ? Blocks.TORCH : SOUL_TORCH;
                    set(level, LODGE.offset(x, y, z), b);
                }
            }
        }
    }

    private static void set(ServerLevel level, BlockPos pos, Block block) {
        if (!level.getBlockState(pos).is(block)) {
            level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_CLIENTS);
        }
    }
}
