package com.cricketcraft.chisel.api;

import net.minecraft.block.Block;
import net.minecraft.world.IBlockAccess;

/**
 * To be implemented on an {@link IBlockAccess} that renders blocks in a color of its own, so connected textures are
 * tinted with it instead of {@link Block#colorMultiplier}.
 */
public interface IColorAccess {

    /**
     * The color to tint the block being rendered with, used like {@link Block#colorMultiplier}.
     *
     * @param block The block being rendered.
     * @param x     X coord of the block being rendered.
     * @param y     Y coord of the block being rendered.
     * @param z     Z coord of the block being rendered.
     * @return The color as RGB, {@code 0xFFFFFF} for no tint.
     */
    int colorMultiplier(Block block, int x, int y, int z);
}
