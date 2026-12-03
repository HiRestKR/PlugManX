package kr.hirest.plugman.paper;

import io.papermc.paper.ServerBuildInfo;

/**
 * The running server build. Forks of Paper run the same jar, so the build is told with its brand; only Paper itself, of
 * the build PlugManX is compiled against, is the verified one. Any other build is allowed when the self-check passes.
 *
 * @param text brand and version, as the console shows it
 */
record ServerBuild(String text, boolean verified) {
    static final String VERIFIED_VERSION = "26.3";
    static final int VERIFIED_BUILD = 271;

    static ServerBuild of(ServerBuildInfo info) {
        var version = info.asString(ServerBuildInfo.StringRepresentation.VERSION_SIMPLE);
        var verified = info.brandId().equals(ServerBuildInfo.BRAND_PAPER_ID) && info.minecraftVersionId().equals(VERIFIED_VERSION)
            && info.buildNumber().orElse(-1) == VERIFIED_BUILD;
        return new ServerBuild(info.brandName() + " " + version, verified);
    }

    static String verifiedText() {
        return "Paper " + VERIFIED_VERSION + "-" + VERIFIED_BUILD;
    }
}
