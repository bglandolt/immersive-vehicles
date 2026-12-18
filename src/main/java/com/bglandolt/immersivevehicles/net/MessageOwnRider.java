package com.bglandolt.immersivevehicles.net;

import com.bglandolt.immersivevehicles.deck.RiderSyncServer;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * Client to server, every tick the client's own player rides a deck: where the player stands on
 * the deck, in deck-local coordinates. The server checks it and passes it on in
 * {@link MessageRiderSync} to everyone else near the deck.
 */
public class MessageOwnRider implements IMessage {
    int deckId;
    float x, y, z;

    public MessageOwnRider() {}

    public MessageOwnRider(int deckId, float x, float y, float z) {
        this.deckId = deckId;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(deckId);
        buf.writeFloat(x);
        buf.writeFloat(y);
        buf.writeFloat(z);
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        deckId = buf.readInt();
        x = buf.readFloat();
        y = buf.readFloat();
        z = buf.readFloat();
    }

    public static class Handler implements IMessageHandler<MessageOwnRider, IMessage> {
        @Override
        public IMessage onMessage(MessageOwnRider msg, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> RiderSyncServer.report(player, msg.deckId, msg.x, msg.y, msg.z));
            return null;
        }
    }
}
