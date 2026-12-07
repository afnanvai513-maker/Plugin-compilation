package com.violet.discord;

import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.EnumSet;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.regex.Pattern;

/** Streams server console output to channels.console (IPs masked, login passwords redacted). */
public final class ConsoleStream {

    private static final Pattern IP = Pattern.compile("\\b\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\b");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[;\\d]*m|§.");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)(issued server command: /(?:[a-z0-9_]+:)?(?:login|register|changepass))\\b.*");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private final VioletDiscord plugin;
    private final Queue<String> queue = new ConcurrentLinkedQueue<>();
    private Appender appender;
    private BukkitTask task;

    public ConsoleStream(VioletDiscord plugin) { this.plugin = plugin; }

    private final class Appender extends AbstractAppender {
        Appender() { super("VioletDiscordConsole", null, null, true, Property.EMPTY_ARRAY); }

        @Override
        public void append(LogEvent ev) {
            String ln = ev.getLoggerName();
            if (ln != null && (ln.startsWith("net.dv8tion") || ln.contains("okhttp") || ln.startsWith("com.neovisionaries"))) return;
            if (queue.size() > 2000) return;
            String m = ANSI.matcher(ev.getMessage().getFormattedMessage()).replaceAll("");
            m = SECRET.matcher(m).replaceAll("$1 ********");
            if (plugin.getConfig().getBoolean("console.mask-ips", true)) m = IP.matcher(m).replaceAll("x.x.x.x");
            m = m.replace("```", "'''");
            if (m.length() > 1500) m = m.substring(0, 1500) + "...";
            queue.add("[" + LocalTime.now().format(TIME) + " " + ev.getLevel().name() + "] " + m);
        }
    }

    public void start() {
        appender = new Appender();
        appender.start();
        ((org.apache.logging.log4j.core.Logger) LogManager.getRootLogger()).addAppender(appender);
        task = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, this::flush, 40L, 40L);
    }

    public void stop() {
        if (task != null) task.cancel();
        if (appender != null) {
            ((org.apache.logging.log4j.core.Logger) LogManager.getRootLogger()).removeAppender(appender);
            appender.stop();
        }
    }

    private void flush() {
        TextChannel ch = plugin.channel("console");
        if (ch == null) { queue.clear(); return; }
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = queue.poll()) != null) {
            if (sb.length() + line.length() + 1 > 1900) { post(ch, sb); sb.setLength(0); }
            sb.append(line).append('\n');
        }
        if (sb.length() > 0) post(ch, sb);
    }

    private void post(TextChannel ch, StringBuilder sb) {
        ch.sendMessage("```\n" + sb + "```")
                .setAllowedMentions(EnumSet.noneOf(Message.MentionType.class)).queue(null, t -> {});
    }
}
