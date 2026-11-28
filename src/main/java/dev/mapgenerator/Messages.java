package dev.mapgenerator;

import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.store.Coverage;
import java.net.URI;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** Chat text for commands and join messages. */
public final class Messages {
	private Messages() {
	}

	public static MutableComponent prefix() {
		return Component.literal("[MapGen] ").withStyle(ChatFormatting.GOLD);
	}

	public static Component link(String url) {
		if (url == null) {
			return Component.translatable("mapgenerator.web.unavailable").withStyle(ChatFormatting.RED);
		}
		return Component.literal(url).withStyle(style -> style
				.withClickEvent(new ClickEvent.OpenUrl(URI.create(url)))
				.withUnderlined(true)
				.withColor(ChatFormatting.AQUA));
	}

	public static Component welcome(String url, MapArea area) {
		MutableComponent msg = prefix().append(Component.translatable("mapgenerator.welcome", link(url)));
		if (area != null) {
			msg.append(Component.literal(" ")).append(areaSummary(area));
		} else {
			msg.append(Component.literal(" ")).append(Component.translatable("mapgenerator.area.none"));
		}
		return msg;
	}

	public static Component areaSummary(MapArea a) {
		return Component.translatable("mapgenerator.area.summary", a.centerX(), a.centerZ(), a.radius(),
				a.minBlockX(), a.minBlockZ(), a.maxBlockX(), a.maxBlockZ(), a.dimension());
	}

	public static Component progress(Coverage c) {
		if (c == null) {
			return Component.translatable("mapgenerator.progress.pending");
		}
		double pct = c.total() == 0 ? 0 : c.loadedCount() * 100.0 / c.total();
		return Component.translatable("mapgenerator.progress", c.loadedCount(), c.total(), String.format(Locale.ROOT, "%.1f", pct));
	}

	public static Component error(MapGenException e) {
		return prefix().append(Component.translatable("mapgenerator.error." + e.code()).withStyle(ChatFormatting.RED));
	}
}
