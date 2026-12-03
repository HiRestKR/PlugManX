package kr.hirest.plugman.paper.leak;

/**
 * Chunk generators, biome providers and populators that the old plugin gave to a world.
 */
final class WorldChecks {
    private WorldChecks() {
    }

    static void generators(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var world : view.worlds()) {
            if (scan.over(round++)) return;
            var name = Masking.safe(world.getName());
            if (owned.ownsObject(world.getGenerator())) scan.add(HolderText.WORLD, name, HolderText.KIND_GENERATOR, Names.of(world.getGenerator()));
            if (owned.ownsObject(world.getBiomeProvider())) scan.add(HolderText.WORLD, name, HolderText.KIND_BIOMES, Names.of(world.getBiomeProvider()));
            for (var populator : world.getPopulators()) {
                if (owned.ownsObject(populator)) scan.add(HolderText.WORLD, name, HolderText.KIND_POPULATOR, Names.of(populator));
            }
        }
    }
}
