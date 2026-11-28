package dev.mapgenerator.hud;

import dev.mapgenerator.MapController;
import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.session.MapSession;
import dev.mapgenerator.store.Coverage;
import java.util.Locale;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

/** Top-left overlay: capture progress and a pointer to the nearest chunk that is still missing. */
public final class ProgressHud {
	private static final String[] ARROWS = {"↑", "↗", "→", "↘", "↓", "↙", "←", "↖"};
	private static final int BACKGROUND = 0x80000000;

	private ProgressHud() {
	}

	public static void render(GuiGraphicsExtractor graphics, DeltaTracker delta) {
		MapController controller = MapController.get();
		Minecraft client = Minecraft.getInstance();
		if (!controller.config().hud || client.player == null || client.getDebugOverlay().showDebugScreen()) {
			return;
		}
		MapSession session = controller.session();
		MapArea area = session == null ? null : session.area();
		if (area == null) {
			return;
		}
		Coverage coverage = session.coverage();
		Font font = client.font;
		Component line1;
		Component line2 = null;
		if (coverage == null || !coverage.area().equals(area)) {
			line1 = Component.translatable("mapgenerator.hud.preparing");
		} else {
			double pct = coverage.total() == 0 ? 0 : coverage.loadedCount() * 100.0 / coverage.total();
			line1 = Component.translatable("mapgenerator.hud.progress", coverage.loadedCount(), coverage.total(),
					String.format(Locale.ROOT, "%.1f", pct));
			LocalPlayer player = client.player;
			String dimension = MapController.dimensionId(player.level());
			if (!dimension.equals(area.dimension())) {
				line2 = Component.translatable("mapgenerator.hud.other_dimension", area.dimension());
			} else if (coverage.complete()) {
				line2 = Component.translatable("mapgenerator.hud.complete");
			} else {
				int[] target = session.nearestMissing();
				if (target != null) {
					double dx = target[0] * 16 + 8 - player.getX();
					double dz = target[1] * 16 + 8 - player.getZ();
					int distance = (int) Math.round(Math.sqrt(dx * dx + dz * dz));
					float targetYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
					float relative = Mth.wrapDegrees(targetYaw - player.getYRot());
					String arrow = ARROWS[Math.floorMod(Math.round(relative / 45f), 8)];
					line2 = Component.translatable("mapgenerator.hud.nearest", arrow, distance);
				}
			}
		}
		int x = 4;
		int y = 4;
		int width = font.width(line1);
		if (line2 != null) {
			width = Math.max(width, font.width(line2));
		}
		int height = line2 == null ? 12 : 22;
		graphics.fill(x - 2, y - 2, x + width + 2, y + height - 1, BACKGROUND);
		graphics.text(font, line1, x, y, 0xFFFFFFFF, true);
		if (line2 != null) {
			graphics.text(font, line2, x, y + 10, 0xFFFFD866, true);
		}
	}
}
