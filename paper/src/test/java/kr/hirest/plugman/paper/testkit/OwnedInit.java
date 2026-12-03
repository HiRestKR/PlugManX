package kr.hirest.plugman.paper.testkit;

import io.netty.channel.Channel;
import io.papermc.paper.network.ChannelInitializeListener;

/** A channel initialize listener of a plugin. */
public class OwnedInit implements ChannelInitializeListener {
    @Override
    public void afterInitChannel(Channel channel) {
    }
}
