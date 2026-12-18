package com.bglandolt.immersivevehicles.net;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * Server to client, every tick a deck has riders: who is on the deck and where, in deck-local
 * coordinates. 4 + 4 + 16 bytes per rider, so a deck with 10 riders costs under 200 bytes a tick,
 * and only to players near that deck.
 */
public class MessageRiderSync implements IMessage {
    /** Hard cap per packet, so a crowded deck can't make a huge packet. */
    public static final int MAX_RIDERS = 64;

    int deckId;
    int[] ids = new int[0];
    float[] xyz = new float[0];

    public MessageRiderSync() {}

    public MessageRiderSync(int deckId, int[] ids, float[] xyz) {
        this.deckId = deckId;
        this.ids = ids;
        this.xyz = xyz;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(deckId);
        buf.writeShort(ids.length);
        for (int i = 0; i < ids.length; i++) {
            buf.writeInt(ids[i]);
            buf.writeFloat(xyz[i * 3]);
            buf.writeFloat(xyz[i * 3 + 1]);
            buf.writeFloat(xyz[i * 3 + 2]);
        }
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        deckId = buf.readInt();
        int n = Math.min(buf.readShort(), MAX_RIDERS);
        ids = new int[n];
        xyz = new float[n * 3];
        for (int i = 0; i < n; i++) {
            ids[i] = buf.readInt();
            xyz[i * 3] = buf.readFloat();
            xyz[i * 3 + 1] = buf.readFloat();
            xyz[i * 3 + 2] = buf.readFloat();
        }
    }

    public static class Handler implements IMessageHandler<MessageRiderSync, IMessage> {
        @Override
        public IMessage onMessage(MessageRiderSync msg, MessageContext ctx) {
            // Network thread: hand over to the client thread. The proxy keeps client classes out of
            // the dedicated server.
            ImmersiveVehicles.proxy.onRiderSync(msg.deckId, msg.ids, msg.xyz);
            return null;
        }
    }
}
