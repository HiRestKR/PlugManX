package kr.hirest.plugman.paper.leak;

/**
 * Registrations that other parts of the server keep for plugins: services, plugin channels and permission attachments.
 */
final class ServiceChecks {
    private ServiceChecks() {
    }

    static void services(ServerView view, LoaderSet owned, Scan scan) {
        var manager = view.services();
        var round = 0;
        for (var service : manager.getKnownServices()) {
            if (scan.over(round++)) return;
            for (var registration : manager.getRegistrations(service)) {
                var type = owned.ownsClass(service);
                var provider = owned.ownsObject(registration.getProvider());
                var plugin = owned.ownsObject(registration.getPlugin());
                if (!type && !provider && !plugin) continue;
                var part = type ? HolderText.PART_SERVICE_CLASS.text()
                    : provider ? HolderText.PART_SERVICE_PROVIDER.text(Names.of(registration.getProvider())) : HolderText.PART_SERVICE_PLUGIN.text();
                scan.add(HolderText.SERVICE, service.getName(), part);
            }
        }
    }

    static void channels(ServerView view, LoaderSet owned, Scan scan) {
        var messenger = view.messenger();
        var round = 0;
        for (var channel : messenger.getIncomingChannels()) {
            if (scan.over(round++)) return;
            for (var registration : messenger.getIncomingChannelRegistrations(channel)) {
                if (owned.ownsObject(registration.getListener()) || owned.ownsObject(registration.getPlugin())) {
                    scan.add(HolderText.CHANNEL_IN, Masking.safe(channel), Names.of(registration.getListener()));
                }
            }
        }
        for (var entry : view.outgoingChannels().entrySet()) {
            if (scan.over(round++)) return;
            if (owned.ownsObject(entry.getKey())) scan.add(HolderText.CHANNEL_OUT, entry.getValue().stream().map(Masking::safe).toList());
        }
    }

    static void attachments(ServerView view, LoaderSet owned, Scan scan) {
        var round = 0;
        for (var attachment : view.consoleAttachments()) {
            if (scan.over(round++)) return;
            if (owns(attachment, owned)) scan.add(HolderText.ATTACHMENT, HolderText.WHO_CONSOLE, Names.plugin(attachment.getPlugin(), owned));
        }
        for (var player : view.attachments().entrySet()) {
            for (var attachment : player.getValue()) {
                if (scan.over(round++)) return;
                if (owns(attachment, owned)) {
                    scan.add(HolderText.ATTACHMENT, HolderText.WHO_PLAYER.text(player.getKey()), Names.plugin(attachment.getPlugin(), owned));
                }
            }
        }
    }

    private static boolean owns(org.bukkit.permissions.PermissionAttachment attachment, LoaderSet owned) {
        return owned.ownsObject(attachment.getPlugin()) || owned.ownsObject(attachment.getRemovalCallback());
    }
}
