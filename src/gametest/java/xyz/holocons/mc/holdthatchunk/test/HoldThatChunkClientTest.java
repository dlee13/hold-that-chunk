package xyz.holocons.mc.holdthatchunk.test;

import java.lang.reflect.Field;
import java.util.Set;

import com.terraformersmc.modmenu.api.ModMenuApi;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.MixinEnvironment;
import xyz.holocons.mc.holdthatchunk.HoldThatChunkMod;
import xyz.holocons.mc.holdthatchunk.ModMenuIntegration;

/**
 * Flies east through a flat world with a render distance of 12 and checks that chunks the server
 * forgets stay loaded on the client, that they are dropped once they are farther away than the
 * unload distance, and that the server render distance can be ignored.
 */
public class HoldThatChunkClientTest implements FabricClientGameTest {
	private static final int RENDER_DISTANCE = 12;

	@Override
	public void runTest(ClientGameTestContext context) {
		MixinEnvironment.getCurrentEnvironment().audit();
		ok("every mixin applies");

		context.runOnClient(mc -> mc.options.renderDistance().set(RENDER_DISTANCE));
		HoldThatChunkMod.CONFIG.chunkUnloadDistance = 64;
		HoldThatChunkMod.CONFIG.ignoreServerRenderDistance = false;

		try (TestSingleplayerContext sp = context.worldBuilder().create()) {
			TestServerContext server = sp.getServer();
			server.runCommand("gamemode spectator @a");
			moveTo(context, sp, 0, 0);

			// The server forgets the chunks more than 12 chunks behind the player, but the client
			// storage reaches 15 chunks, so the held chunks at x = -6 to -4 stay visible.
			moveTo(context, sp, 9, 0);
			check(!server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getChunkTrackingView().contains(-5, 0)),
				"the server no longer tracks chunk -5, 0 after moving to chunk 9");
			check(context.computeOnClient(mc -> mc.level.getChunkSource().hasChunk(-5, 0)), "the client still holds chunk -5, 0");
			check(pending(context).contains(new ChunkPos(-5, 0)), "the forget packet for chunk -5, 0 was deferred");
			context.takeScreenshot("hold-that-chunk-held");

			// Cleanup runs after the player moves 8 chunks. Moving 8 chunks south keeps chunk -5, 0
			// inside client storage and outside the server view, so only the mod can drop it.
			HoldThatChunkMod.CONFIG.chunkUnloadDistance = 8;
			moveTo(context, sp, 9, 8);
			check(!context.computeOnClient(mc -> mc.level.getChunkSource().hasChunk(-5, 0)), "chunk -5, 0 is dropped once it is beyond the unload distance");
			check(!pending(context).contains(new ChunkPos(-5, 0)), "dropped chunks leave the pending set");

			// Ignoring the server render distance keeps the client view radius when the server
			// shrinks it.
			HoldThatChunkMod.CONFIG.ignoreServerRenderDistance = true;
			context.runOnClient(mc -> mc.getConnection().handleSetChunkCacheRadius(new ClientboundSetChunkCacheRadiusPacket(4)));
			check(context.computeOnClient(mc -> mc.options.getEffectiveRenderDistance()) == RENDER_DISTANCE,
				"a server radius of 4 is ignored when the option is on");
			HoldThatChunkMod.CONFIG.ignoreServerRenderDistance = false;
			context.runOnClient(mc -> mc.getConnection().handleSetChunkCacheRadius(new ClientboundSetChunkCacheRadiusPacket(4)));
			check(context.computeOnClient(mc -> mc.options.getEffectiveRenderDistance()) == 4,
				"a server radius of 4 applies when the option is off");
			context.runOnClient(mc -> mc.getConnection().handleSetChunkCacheRadius(new ClientboundSetChunkCacheRadiusPacket(RENDER_DISTANCE)));
		}

		ModMenuApi menu = new ModMenuIntegration();
		context.runOnClient(mc -> {
			Screen screen = menu.getModConfigScreenFactory().create(mc.gui.screen());
			mc.gui.setScreen(screen);
		});
		context.waitTicks(2);
		check(context.computeOnClient(mc -> mc.gui.screen() != null && mc.gui.screen().getClass().getName().startsWith("me.shedaniel.clothconfig2")),
			"the Mod Menu config screen opens with Cloth Config");
		context.takeScreenshot("hold-that-chunk-config");
		context.runOnClient(mc -> mc.gui.screen().onClose());
	}

	private static void moveTo(ClientGameTestContext context, TestSingleplayerContext sp, int chunkX, int chunkZ) {
		sp.getServer().runCommand("tp @a " + (chunkX * 16 + 8) + " 0 " + (chunkZ * 16 + 8));
		context.waitFor(mc -> mc.player != null && mc.player.chunkPosition().equals(new ChunkPos(chunkX, chunkZ)), 100);
		// Wait for the chunk at the leading edge of the view, then give the server time to send
		// the forget packets for the trailing edge.
		int edge = chunkX + RENDER_DISTANCE - 1;
		context.waitFor(mc -> mc.level.getChunkSource().hasChunk(edge, chunkZ), 600);
		context.waitTicks(60);
	}

	@SuppressWarnings("unchecked")
	private static Set<ChunkPos> pending(ClientGameTestContext context) {
		return context.computeOnClient(mc -> {
			try {
				Field field = HoldThatChunkMod.UNLOADER.getClass().getDeclaredField("chunkUnloadSet");
				field.setAccessible(true);
				return Set.copyOf((Set<ChunkPos>) field.get(HoldThatChunkMod.UNLOADER));
			} catch (ReflectiveOperationException e) {
				throw new RuntimeException(e);
			}
		});
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			System.out.println("[HoldThatChunkTest] FAIL: " + message);
			throw new AssertionError(message);
		}
		ok(message);
	}

	private static void ok(String message) {
		System.out.println("[HoldThatChunkTest] ok: " + message);
	}
}
