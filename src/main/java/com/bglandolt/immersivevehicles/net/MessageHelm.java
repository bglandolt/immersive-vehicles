package com.bglandolt.immersivevehicles.net;

import com.bglandolt.immersivevehicles.entity.EntityMovingPlatform;
import io.netty.buffer.ByteBuf;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.simpleimpl.IMessage;
import net.minecraftforge.fml.common.network.simpleimpl.IMessageHandler;
import net.minecraftforge.fml.common.network.simpleimpl.MessageContext;

/**
 * Client to server (stage 5): the captain's wheel. TAKE names the wheel's deck-local cell; the
 * server checks it is a wheel, within reach, on a structure the player stands on, and nobody else's
 * (EntityMovingPlatform.helmTake). RELEASE lets go. INPUT carries the helmsman's keys as one byte,
 * sent when they change and every 5 ticks; the server alone moves the structure from them.
 */
public class MessageHelm implements IMessage {
    public static final byte TAKE = 0, RELEASE = 1, INPUT = 2;
    /** Sneak + right-click on a held-by-nobody wheel aboard: put the structure back as blocks (x, y, z: the wheel's cell). */
    public static final byte PLACE = 3;
    /** Right-click on a chest aboard (x, y, z: its cell). */
    public static final byte OPEN = 4;
    /** Sneak + right-click on a captain's wheel in the world: build the ship around it (deckId unused; x, y, z: world position). */
    public static final byte ASSEMBLE = 5;

    byte kind;
    int deckId;
    int x, y, z;
    int keys;

    public MessageHelm() {}

    public static MessageHelm take(int deckId, int x, int y, int z) {
        MessageHelm m = new MessageHelm();
        m.kind = TAKE;
        m.deckId = deckId;
        m.x = x;
        m.y = y;
        m.z = z;
        return m;
    }

    public static MessageHelm at(byte kind, int deckId, int x, int y, int z) {
        MessageHelm m = take(deckId, x, y, z);
        m.kind = kind;
        return m;
    }

    public static MessageHelm release(int deckId) {
        MessageHelm m = new MessageHelm();
        m.kind = RELEASE;
        m.deckId = deckId;
        return m;
    }

    public static MessageHelm input(int deckId, int keys) {
        MessageHelm m = new MessageHelm();
        m.kind = INPUT;
        m.deckId = deckId;
        m.keys = keys;
        return m;
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeByte(kind);
        buf.writeInt(deckId);
        if (kind == TAKE || kind == PLACE || kind == OPEN) {
            buf.writeShort(x);
            buf.writeShort(y);
            buf.writeShort(z);
        } else if (kind == ASSEMBLE) {
            buf.writeInt(x);
            buf.writeInt(y);
            buf.writeInt(z);
        } else if (kind == INPUT) {
            buf.writeByte(keys);
        }
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        kind = buf.readByte();
        deckId = buf.readInt();
        if (kind == TAKE || kind == PLACE || kind == OPEN) {
            x = buf.readShort();
            y = buf.readShort();
            z = buf.readShort();
        } else if (kind == ASSEMBLE) {
            x = buf.readInt();
            y = buf.readInt();
            z = buf.readInt();
        } else if (kind == INPUT) {
            keys = buf.readUnsignedByte();
        }
    }

    public static class Handler implements IMessageHandler<MessageHelm, IMessage> {
        @Override
        public IMessage onMessage(MessageHelm m, MessageContext ctx) {
            EntityPlayerMP player = ctx.getServerHandler().player;
            player.getServerWorld().addScheduledTask(() -> {
                if (m.kind == ASSEMBLE) {
                    com.bglandolt.immersivevehicles.block.BlockCaptainsWheel.assemble(player, new net.minecraft.util.math.BlockPos(m.x, m.y, m.z));
                    return;
                }
                Entity e = player.world.getEntityByID(m.deckId);
                if (!(e instanceof EntityMovingPlatform) || e.isDead) return;
                EntityMovingPlatform deck = (EntityMovingPlatform) e;
                if (m.kind == TAKE) deck.helmTake(player, m.x, m.y, m.z);
                else if (m.kind == RELEASE) deck.helmRelease(player);
                else if (m.kind == INPUT) deck.helmInput(player, m.keys);
                else if (m.kind == OPEN) deck.chestOpen(player, m.x, m.y, m.z);
                else if (m.kind == PLACE) deck.helmPlace(player, m.x, m.y, m.z);
            });
            return null;
        }
    }
}
