package com.bglandolt.immersivevehicles.net;

import com.bglandolt.immersivevehicles.deck.RiderSyncServer;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * Client to server, every tick the client's own player is on or next to a deck: which path tick
 * the client's copy of the deck was at, and where the player stood relative to it. Sent just
 * before vanilla's movement packet for the same moment. The server never takes the position as
 * the answer: it only uses the pair to learn which frame the client was in, then checks the
 * position vanilla gave it (RiderSyncServer) and relays the checked one in
 * {@link MessageRiderSync}.
 */
public class MessageOwnRider implements IMessage {
    int deckId;
    /** The client's deck path tick, low 31 bits. */
    int pathTick31;
    float x, y, z;

    public MessageOwnRider() {}

    public MessageOwnRider(int deckId, int pathTick31, float x, float y, float z) {
        this.deckId = deckId;
        this.pathTick31 = pathTick31 & 0x7FFFFFFF;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(deckId);
        buf.writeInt(pathTick31);
        buf.writeFloat(x);
        buf.writeFloat(y);
        buf.writeFloat(z);
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        deckId = buf.readInt();
        pathTick31 = buf.readInt() & 0x7FFFFFFF;
        x = buf.readFloat();
        y = buf.readFloat();
        z = buf.readFloat();
    }

    public static class Handler implements IMessageHandler<MessageOwnRider, IMessage> {
        @Override
        public IMessage onMessage(MessageOwnRider msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> RiderSyncServer.report(player, msg.deckId, msg.pathTick31, msg.x, msg.y, msg.z));
            return null;
        }
    }
}
