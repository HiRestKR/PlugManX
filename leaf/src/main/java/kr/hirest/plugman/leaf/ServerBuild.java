package kr.hirest.plugman.leaf;

import io.papermc.paper.ServerBuildInfo;
import net.kyori.adventure.key.Key;

import java.util.List;
import java.util.stream.Collectors;

/**
 * The running server build. Forks run the same jar, so the build is told with its brand; only the builds that PlugManX
 * was checked on are verified. Any other build is allowed when the self-check passes.
 *
 * @param text brand and version, as the console shows it
 */
record ServerBuild(String text, boolean verified) {
    private static final Key BRAND = ServerBuildInfo.BRAND_LEAF_ID;
    private static final String BRAND_NAME = "Leaf";
    static final List<Integer> VERIFIED_BUILDS = List.of(22, 39);
    static final String VERIFIED_VERSION = "26.3";

    static ServerBuild of(ServerBuildInfo info) {
        var version = info.asString(ServerBuildInfo.StringRepresentation.VERSION_SIMPLE);
        var verified = info.brandId().equals(BRAND) && info.minecraftVersionId().equals(VERIFIED_VERSION)
            && VERIFIED_BUILDS.contains(info.buildNumber().orElse(-1));
        return new ServerBuild(info.brandName() + " " + version, verified);
    }

    static String verifiedText() {
        return VERIFIED_BUILDS.stream().map(build -> BRAND_NAME + " " + VERIFIED_VERSION + "-" + build).collect(Collectors.joining(", "));
    }
}
