package kr.hirest.plugman.paper.leak;

import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Review finding 13: a player without a connection or a channel (plugins that fake players) must not break the netty group.
 * The server classes cannot be made without a server, so only the null checks are tested; the real objects are a server check.
 */
class PipelineOfTest {
    @Test
    void aPlayerWithoutAListenerOrAChannelGivesNoPipelineInsteadOfAFailure() {
        assertNull(LiveServerView.pipelineOf((ServerGamePacketListenerImpl) null));
        assertNull(LiveServerView.pipelineOf((Channel) null));
    }

    @Test
    void aPlayerWithAChannelGivesItsPipeline() {
        var channel = new EmbeddedChannel();
        assertSame(channel.pipeline(), LiveServerView.pipelineOf(channel));
        channel.finishAndReleaseAll();
    }
}
