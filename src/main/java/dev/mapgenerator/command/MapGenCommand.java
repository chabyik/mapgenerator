package dev.mapgenerator.command;

import static com.mojang.brigadier.arguments.IntegerArgumentType.getInteger;
import static com.mojang.brigadier.arguments.IntegerArgumentType.integer;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.argument;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import dev.mapgenerator.MapController;
import dev.mapgenerator.MapGenException;
import dev.mapgenerator.Messages;
import dev.mapgenerator.area.MapArea;
import dev.mapgenerator.session.MapSession;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

/**
 * {@code /mapgen area <radius> [<x> <z>]}, {@code /mapgen info}, {@code /mapgen web}, {@code /mapgen clear},
 * {@code /mapgen hud}.
 */
public final class MapGenCommand {
	private MapGenCommand() {
	}

	public static void register(CommandDispatcher<FabricClientCommandSource> dispatcher) {
		dispatcher.register(literal("mapgen")
				.executes(MapGenCommand::info)
				.then(literal("area")
						.then(argument("radius", integer(1, MapArea.MAX_RADIUS))
								.executes(ctx -> setArea(ctx, null, null))
								.then(argument("x", integer(-30_000_000, 30_000_000))
										.then(argument("z", integer(-30_000_000, 30_000_000))
												.executes(ctx -> setArea(ctx, getInteger(ctx, "x"), getInteger(ctx, "z")))))))
				.then(literal("info").executes(MapGenCommand::info))
				.then(literal("web").executes(MapGenCommand::web))
				.then(literal("clear").executes(MapGenCommand::clear))
				.then(literal("hud").executes(MapGenCommand::toggleHud)));
	}

	private static int setArea(CommandContext<FabricClientCommandSource> ctx, Integer x, Integer z) {
		try {
			MapArea area = MapController.get().setArea(getInteger(ctx, "radius"), x, z);
			ctx.getSource().sendFeedback(Messages.prefix().append(Component.translatable("mapgenerator.area.set"))
					.append(Component.literal(" ")).append(Messages.areaSummary(area)));
			if (area.radius() > MapArea.LARGE_RADIUS_WARNING) {
				ctx.getSource().sendFeedback(Messages.prefix()
						.append(Component.translatable("mapgenerator.area.large", area.sizeBlocks()).withStyle(ChatFormatting.YELLOW)));
			}
			return 1;
		} catch (MapGenException e) {
			ctx.getSource().sendError(Messages.error(e));
			return 0;
		}
	}

	private static int info(CommandContext<FabricClientCommandSource> ctx) {
		MapController controller = MapController.get();
		MapSession session = controller.session();
		FabricClientCommandSource src = ctx.getSource();
		src.sendFeedback(Messages.prefix().append(Component.translatable("mapgenerator.web.url", Messages.link(controller.webUrl()))));
		if (session == null) {
			return 1;
		}
		MapArea area = session.area();
		if (area == null) {
			src.sendFeedback(Messages.prefix().append(Component.translatable("mapgenerator.area.none")));
			return 1;
		}
		src.sendFeedback(Messages.prefix().append(Messages.areaSummary(area)));
		src.sendFeedback(Messages.prefix().append(Messages.progress(session.coverage())));
		return 1;
	}

	private static int web(CommandContext<FabricClientCommandSource> ctx) {
		ctx.getSource().sendFeedback(Messages.prefix()
				.append(Component.translatable("mapgenerator.web.url", Messages.link(MapController.get().webUrl()))));
		return 1;
	}

	private static int clear(CommandContext<FabricClientCommandSource> ctx) {
		try {
			MapController.get().clearArea();
			ctx.getSource().sendFeedback(Messages.prefix().append(Component.translatable("mapgenerator.area.cleared")));
			return 1;
		} catch (MapGenException e) {
			ctx.getSource().sendError(Messages.error(e));
			return 0;
		}
	}

	private static int toggleHud(CommandContext<FabricClientCommandSource> ctx) {
		var config = MapController.get().config();
		config.hud = !config.hud;
		config.save();
		ctx.getSource().sendFeedback(Messages.prefix()
				.append(Component.translatable(config.hud ? "mapgenerator.hud.on" : "mapgenerator.hud.off")));
		return 1;
	}
}
