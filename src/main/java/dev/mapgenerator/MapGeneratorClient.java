package dev.mapgenerator;

import dev.mapgenerator.command.MapGenCommand;
import dev.mapgenerator.hud.ProgressHud;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class MapGeneratorClient implements ClientModInitializer {
	public static final String MOD_ID = "mapgenerator";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		MapController controller = MapController.get();
		controller.init();

		ClientLifecycleEvents.CLIENT_STARTED.register(client -> controller.onClientStarted());
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> controller.onClientStopping());
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> controller.onJoin(client));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> controller.onDisconnect());
		ClientChunkEvents.CHUNK_LOAD.register(controller::onChunkLoad);
		ClientTickEvents.END_CLIENT_TICK.register(controller::onTick);
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> MapGenCommand.register(dispatcher));
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "progress"), ProgressHud::render);
	}
}
