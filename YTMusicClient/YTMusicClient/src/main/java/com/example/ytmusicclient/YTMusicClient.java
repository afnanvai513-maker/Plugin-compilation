package com.example.ytmusicclient;

import net.dimaskama.mcef.api.MCEFApi;
import net.dimaskama.mcef.api.MCEFBrowser;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

/**
 * Server URL pathay -> lukano Chromium browser e khole -> ekta fake click pathay (autoplay unlock) -> gaan bajte thake.
 * Disconnect korle browser bondho.
 */
public final class YTMusicClient implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("ytmusic-client");
    private static final int CLICK_EVERY_TICKS = 40; // 2s
    private static final int MAX_CLICKS = 8;

    private static String pendingUrl;
    private static String browserUrl;
    private static MCEFBrowser browser;
    private static int clicksDone;
    private static int tickCounter;

    @Override
    public void onInitializeClient() {
        PayloadTypeRegistry.clientboundPlay().register(LinkPayload.TYPE, LinkPayload.CODEC);
        ClientPlayNetworking.registerGlobalReceiver(LinkPayload.TYPE, (payload, context) -> {
            pendingUrl = payload.url();
            MCEFApi.initialize(); // Chromium download/setup shuru (prothombar ~150MB)
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> tick());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            pendingUrl = null;
            closeBrowser();
        });
    }

    private static void tick() {
        String url = pendingUrl;
        if (url == null) return;

        if (browser == null || !url.equals(browserUrl)) {
            CompletableFuture<MCEFApi> f = MCEFApi.getInstanceFuture();
            if (!f.isDone()) return; // MCEF ekhono ready na
            if (f.isCompletedExceptionally()) {
                LOG.error("MCEF failed to initialize, music disabled");
                pendingUrl = null;
                return;
            }
            closeBrowser();
            String full = url + (url.contains("?") ? "&" : "?") + "auto=1";
            browser = f.join().createBrowser(full, false);
            browser.resize(640, 360); // creation er por-e-i call korte hoy; YouTube er min 200x200 lage
            browserUrl = url;
            clicksDone = 0;
            tickCounter = 0;
            LOG.info("YTMusic browser started");
            return;
        }

        // Page load hole ekta real-ish click pathai, jate Chromium autoplay allow kore
        if (clicksDone < MAX_CLICKS && ++tickCounter >= CLICK_EVERY_TICKS) {
            tickCounter = 0;
            clicksDone++;
            MouseButtonEvent e = new MouseButtonEvent(100, 100, new MouseButtonInfo(0, 0));
            browser.setFocus(true);
            browser.onMouseMoved(100, 100);
            browser.onMouseClicked(e, false);
            browser.onMouseReleased(e);
        }
    }

    private static void closeBrowser() {
        if (browser != null) {
            try {
                browser.close();
            } catch (Exception ex) {
                LOG.warn("Browser close failed: {}", ex.toString());
            }
            browser = null;
            browserUrl = null;
        }
    }
}
