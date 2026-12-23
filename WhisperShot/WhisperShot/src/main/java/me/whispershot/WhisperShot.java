package me.whispershot;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;

public class WhisperShot implements ClientModInitializer {
    private static final int CHUNK = 30_000, MAX_CHUNKS = 30;

    // every packet is: int index, int total, then image bytes
    public record Shot(byte[] data) implements CustomPacketPayload {
        public static final Type<Shot> TYPE = new Type<>(Identifier.fromNamespaceAndPath("whisper", "shot"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Shot> CODEC = StreamCodec.of(
                (buf, shot) -> buf.writeBytes(shot.data),
                buf -> {
                    byte[] d = new byte[buf.readableBytes()];
                    buf.readBytes(d);
                    return new Shot(d);
                });
        @Override public Type<Shot> type() { return TYPE; }
    }

    private File previewed;
    private final ByteArrayOutputStream incoming = new ByteArrayOutputStream();
    private int expected;

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.serverboundPlay().register(Shot.TYPE, Shot.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(Shot.TYPE, Shot.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(Shot.TYPE, (shot, context) ->
                context.client().execute(() -> receive(shot.data())));
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) ->
                dispatcher.register(ClientCommands.literal("shot")
                        .then(ClientCommands.literal("preview").executes(c -> preview(c.getSource())))
                        .then(ClientCommands.literal("send").executes(c -> send(c.getSource())))));
    }

    private static void say(FabricClientCommandSource source, String text) {
        source.sendFeedback(Component.literal("[Shot] " + text));
    }

    // uses the newest screenshot you took yourself with the normal screenshot key
    private int preview(FabricClientCommandSource source) {
        File dir = new File(Minecraft.getInstance().gameDirectory, "screenshots");
        File[] files = dir.listFiles((d, n) -> n.endsWith(".png"));
        if (files == null || files.length == 0) {
            say(source, "Press the screenshot key (F2) first.");
            return 0;
        }
        previewed = Arrays.stream(files).max(Comparator.comparingLong(File::lastModified)).get();
        open(previewed);
        say(source, previewed.getName() + " selected. Type /shot send to share it.");
        return 1;
    }

    // opens the image with the computer's default viewer, without a shell
    private static void open(File file) {
        String os = System.getProperty("os.name").toLowerCase();
        String path = file.getAbsolutePath();
        ProcessBuilder command = os.contains("win")
                ? new ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", path)
                : new ProcessBuilder(os.contains("mac") ? "open" : "xdg-open", path);
        try {
            command.start();
        } catch (IOException e) {
            var player = Minecraft.getInstance().player;
            if (player != null) player.sendSystemMessage(Component.literal("[Shot] Open this file yourself: " + path));
        }
    }

    private int send(FabricClientCommandSource source) {
        if (previewed == null) {
            say(source, "Use /shot preview first.");
            return 0;
        }
        if (!ClientPlayNetworking.canSend(Shot.TYPE)) {
            say(source, "This server does not support screenshots.");
            return 0;
        }
        try {
            byte[] jpg = compress(previewed);
            int total = (jpg.length + CHUNK - 1) / CHUNK;
            if (total > MAX_CHUNKS) {
                say(source, "Screenshot is too large.");
                return 0;
            }
            for (int i = 0; i < total; i++) {
                int len = Math.min(CHUNK, jpg.length - i * CHUNK);
                ByteBuffer packet = ByteBuffer.allocate(8 + len).putInt(i).putInt(total).put(jpg, i * CHUNK, len);
                ClientPlayNetworking.send(new Shot(packet.array()));
            }
            previewed = null;
            say(source, "Uploading...");
            return 1;
        } catch (IOException e) {
            say(source, "Could not read the screenshot.");
            return 0;
        }
    }

    private static byte[] compress(File file) throws IOException {
        BufferedImage source = ImageIO.read(file);
        if (source == null) throw new IOException("Not an image");
        double scale = Math.min(1.0, 1280.0 / source.getWidth());
        int w = (int) (source.getWidth() * scale), h = (int) (source.getHeight() * scale);
        BufferedImage small = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = small.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(source, 0, 0, w, h, null);
        g.dispose();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.8f);
            writer.write(null, new IIOImage(small, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private void receive(byte[] data) {
        if (data.length < 8) return;
        ByteBuffer packet = ByteBuffer.wrap(data);
        int index = packet.getInt(), total = packet.getInt();
        if (index == 0) {
            incoming.reset();
            expected = 0;
        }
        if (total > MAX_CHUNKS || index != expected) return;
        incoming.write(data, 8, data.length - 8);
        if (++expected < total) return;
        byte[] jpg = incoming.toByteArray();
        incoming.reset();
        expected = 0;
        if (jpg.length < 3 || jpg[0] != (byte) 0xFF || jpg[1] != (byte) 0xD8) return;
        try {
            File dir = new File(Minecraft.getInstance().gameDirectory, "whispershot");
            Files.createDirectories(dir.toPath());
            File file = new File(dir, System.currentTimeMillis() + ".jpg");
            Files.write(file.toPath(), jpg);
            open(file);
        } catch (IOException e) {
            var player = Minecraft.getInstance().player;
            if (player != null) player.sendSystemMessage(Component.literal("[Shot] Could not save the image."));
        }
    }
}
