package dev.mapgenerator.capture;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;

/**
 * Finds the surface block of every column in a chunk, following vanilla {@code MapItem#update}.
 * Dimensions with a ceiling (the Nether) are scanned from just below the roof instead.
 */
public final class ColumnSampler {
	private ColumnSampler() {
	}

	public static ChunkSample sample(Level level, LevelChunk chunk) {
		ChunkPos pos = chunk.getPos();
		ChunkSample out = ChunkSample.empty(pos.x(), pos.z());
		int minY = level.getMinY();
		boolean ceiling = level.dimensionType().hasCeiling();
		int ceilingStart = minY + level.dimensionType().logicalHeight() - 1;
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
		int baseX = pos.getMinBlockX();
		int baseZ = pos.getMinBlockZ();

		for (int z = 0; z < 16; z++) {
			for (int x = 0; x < 16; x++) {
				int wx = baseX + x;
				int wz = baseZ + z;
				int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, wx, wz) + 1;
				if (ceiling) {
					y = Math.min(y - 1, ceilingStart);
					// skip the roof: walk down through solid blocks to the first air gap
					while (y > minY && !chunk.getBlockState(p.set(wx, y, wz)).isAir()) {
						y--;
					}
					y++;
				}
				int index = z * 16 + x;
				if (y <= minY) {
					// empty column (e.g. the End void): leave it transparent
					out.heights()[index] = (short) minY;
					continue;
				}
				BlockState state;
				do {
					p.set(wx, --y, wz);
					state = chunk.getBlockState(p);
				} while (state.getMapColor(level, p) == MapColor.NONE && y > minY);

				int depth = 0;
				if (y > minY && !state.getFluidState().isEmpty()) {
					int solidY = y - 1;
					below.set(p);
					BlockState belowState;
					do {
						below.setY(solidY--);
						belowState = chunk.getBlockState(below);
						depth++;
					} while (solidY > minY && !belowState.getFluidState().isEmpty());
					state = correctStateForFluid(level, state, p);
				}

				out.colorIds()[index] = (byte) state.getMapColor(level, p).id;
				out.heights()[index] = (short) y;
				out.waterDepth()[index] = (byte) Math.min(depth, 255);
			}
		}
		return out;
	}

	private static BlockState correctStateForFluid(Level level, BlockState state, BlockPos pos) {
		FluidState fluid = state.getFluidState();
		return !fluid.isEmpty() && !state.isFaceSturdy(level, pos, Direction.UP) ? fluid.createLegacyBlock() : state;
	}
}
