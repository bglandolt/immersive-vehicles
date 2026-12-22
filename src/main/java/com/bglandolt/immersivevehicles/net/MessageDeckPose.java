package com.bglandolt.immersivevehicles.net;

import com.bglandolt.immersivevehicles.ImmersiveVehicles;
import io.netty.buffer.ByteBuf;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * Server to client (stage 5): where a steered structure was, and which way it faced, at one of its
 * ticks. Sent every tick while it moves and every 5 ticks while it is still, to players within
 * 128 blocks; about 44 bytes. A steered structure's pose isn't a function of its tick, so it has to
 * be sent; clients play the poses back a little behind the newest (EntityMovingPlatform.Helm).
 */
public class MessageDeckPose implements IMessage {
    int deckId;
    long tick;
    double x, y, z, yaw;

    public MessageDeckPose() {}

    public MessageDeckPose(int deckId, long tick, double x, double y, double z, double yaw) {
        this.deckId = deckId;
        this.tick = tick;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeInt(deckId);
        buf.writeLong(tick);
        buf.writeDouble(x);
        buf.writeDouble(y);
        buf.writeDouble(z);
        buf.writeDouble(yaw);
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        deckId = buf.readInt();
        tick = buf.readLong();
        x = buf.readDouble();
        y = buf.readDouble();
        z = buf.readDouble();
        yaw = buf.readDouble();
    }

    public static class Handler implements IMessageHandler<MessageDeckPose, IMessage> {
        @Override
        public IMessage onMessage(MessageDeckPose m, MessageContext ctx) {
            ImmersiveVehicles.proxy.onDeckPose(m.deckId, m.tick, m.x, m.y, m.z, m.yaw);
            return null;
        }
    }
}
