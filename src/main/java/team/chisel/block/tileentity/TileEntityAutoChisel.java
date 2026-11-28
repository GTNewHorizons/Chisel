package team.chisel.block.tileentity;

import java.util.List;

import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.inventory.ISidedInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.Packet;
import net.minecraft.network.play.server.S35PacketUpdateTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.EnumChatFormatting;
import net.minecraft.util.StatCollector;

import com.cricketcraft.chisel.api.IChiselItem;
import com.cricketcraft.chisel.api.carving.CarvingUtils;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import team.chisel.Features;
import team.chisel.carving.Carving;
import team.chisel.client.GeneralChiselClient;
import team.chisel.init.ChiselItems;
import team.chisel.network.PacketHandler;
import team.chisel.network.message.MessageAutoChisel;
import team.chisel.network.message.MessageSlotUpdate;
import team.chisel.utils.General;

public class TileEntityAutoChisel extends TileEntity implements ISidedInventory {

    public enum Upgrade {

        SPEED,
        AUTOMATION,
        STACK,
        REVERSION;

        public static final Upgrade[] VALUES = values();

        public String getUnlocalizedName() {
            if (Features.AUTO_CHISEL_UPGRADES.enabled()) {
                return "item.upgrade_" + this.name()
                    .toLowerCase();
            }
            return "chisel.autochisel.upgrade.disabled";
        }

        public String getLocalizedName() {
            String ret = StatCollector.translateToLocal(
                "autochisel.slot." + this.name()
                    .toLowerCase() + ".tooltip");
            if (!Features.AUTO_CHISEL_UPGRADES.enabled()) {
                ret = EnumChatFormatting.RED.toString()
                    .concat(ret);
            }
            return ret;
        }
    }

    public static final int BASE = 0, TARGET = 1, OUTPUT = 2, CHISEL = 3, MIN_UPGRADE = 4;
    private static final int FAST_SPEED = 1, SLOW_SPEED = 4;

    private int progress = 0;

    boolean equal = false;
    private ItemStack[] inventory = new ItemStack[8];
    private String name = "autoChisel";

    // client animation fields

    // used for floating target
    public float xRot, yRot, zRot;

    // used for chisel item rotation
    public static final int maxRot = 60;
    public static final int rotAmnt = 15;
    public float chiselRot;
    public boolean chiseling = false, breakChisel = false;;
    public int toChisel = 1;

    private ItemStack lastBase;

    // Crafting caches to avoid creating a new ItemStack result each tick
    private ItemStack baseCache = null;
    private ItemStack targetCache = null;
    private ItemStack reversionTargetCache = null;

    @Override
    public boolean canUpdate() {
        return true;
    }

    @Override
    public ItemStack decrStackSize(int slot, int size) {
        if (inventory[slot] != null) {
            ItemStack is;
            if (inventory[slot].stackSize <= size) {
                is = inventory[slot];
                inventory[slot] = null;
                return is;
            } else {
                is = inventory[slot].splitStack(size);
                if (inventory[slot].stackSize == 0) inventory[slot] = null;
                return is;
            }
        } else {
            return null;
        }
    }

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        super.readFromNBT(nbt);
        NBTTagList tags = nbt.getTagList("Items", 10);
        inventory = new ItemStack[getSizeInventory()];

        for (int i = 0; i < tags.tagCount(); i++) {
            NBTTagCompound data = tags.getCompoundTagAt(i);
            int j = data.getByte("Slot") & 255;

            if (j >= 0 && j < inventory.length) {
                inventory[j] = ItemStack.loadItemStackFromNBT(data);
            }
        }

        if (nbt.hasKey("CustomName", 8)) {
            this.name = nbt.getString("CustomName");
        }
    }

    @Override
    public void updateEntity() {
        // Client-side visuals
        if (worldObj.isRemote) {
            if (chiseling) {
                chiselRot += rotAmnt;
                if (chiselRot >= maxRot) {
                    // Play Chisel SFX
                    chiselItem(0, getTarget());
                }
            } else {
                chiselRot = Math.max(chiselRot - rotAmnt, 0);
            }
            return;
        }

        // Server-side crafting
        ItemStack base = inventory[BASE];
        ItemStack target = getTarget();
        if (base == null || target == null || !hasChisel()) {
            baseCache = targetCache = resultCache = null;
            return;
        }

        // Something has changed about the recipe, regenerate caches
        if (resultCache == null || baseCache != base || targetCache != target) {
            // Unfiltered chisel result. Actual crafting might fail or be of a lower stack size than this.
            resultCache = CarvingUtils.tryChiselingInto(base, target);
            if (resultCache == null) {
                // Not a valid chisel recipe
                baseCache = targetCache = null;
                return;
            }

            baseCache = base;
            targetCache = target;
        }

        if (progress < (hasUpgrade(Upgrade.SPEED) ? FAST_SPEED : SLOW_SPEED)) {
            if (worldObj.getTotalWorldTime() % 10 == 0) {
                progress++;
            }

            // Update progress and return
            return;
        }

        // Crafting finished
        progress = 0;

        // Use the template's stack size as the max possible for this craft
        int canBeMade = target.getMaxStackSize();

        // If there are items in the output, they count towards the max we can make
        ItemStack output = inventory[OUTPUT];
        if (output != null) {
            canBeMade -= output.stackSize;
        }

        // Can't make more than we have
        canBeMade = Math.min(base.stackSize, canBeMade);

        // If we can't make any, forget it
        if (canBeMade <= 0) {
            return;
        }

        // If we have the stack upgrade, boost the stack size to the max possible, otherwise just one
        resultCache.stackSize = hasUpgrade(Upgrade.STACK) ? canBeMade : 1;

        if (canChisel(resultCache)) {
            // Use (and possibly break) the chisel
            chiselItem(resultCache.stackSize, target);

            // Remove what we made from the input stack and add it to the output stack
            base.stackSize -= resultCache.stackSize;
            if (base.stackSize <= 0) {
                setInventorySlotContents(BASE, null);
                baseCache = null;
            }

            if (output == null) {
                setInventorySlotContents(OUTPUT, resultCache.copy());
            } else {
                inventory[OUTPUT].stackSize += resultCache.stackSize;
                slotChanged(OUTPUT);
            }
        }
    }

    private ItemStack getTarget() {
        // If we have a reversion upgrade, use that for the target
        if (inventory[BASE] != null && hasUpgrade(Upgrade.REVERSION)) {
            if (reversionTargetCache == null) {
                List<ItemStack> possible = Carving.chisel.getItemsForChiseling(inventory[BASE]);
                reversionTargetCache = possible == null || possible.isEmpty() ? null : possible.get(0);
            }
            return reversionTargetCache;
        }

        reversionTargetCache = null;
        return inventory[TARGET];
    }

    private boolean canChisel(ItemStack toMerge) {
        // if the output slot is empty we can merge without checking
        if (inventory[OUTPUT] == null) {
            return true;
        }

        // need to check NBT as well as item
        if (!toMerge.isItemEqual(inventory[OUTPUT]) || !ItemStack.areItemStackTagsEqual(toMerge, inventory[OUTPUT])) {
            return false;
        }

        // we only care about metadata if the item has subtypes
        if (toMerge.getHasSubtypes() && toMerge.getItemDamage() != inventory[OUTPUT].getItemDamage()) {
            return false;
        }

        return ((IChiselItem) inventory[CHISEL].getItem())
            .canChisel(worldObj, inventory[CHISEL], General.getVariation(getTarget()));
    }

    private boolean hasChisel() {
        return inventory[CHISEL] != null && inventory[CHISEL].getItem() instanceof IChiselItem
            && inventory[CHISEL].stackSize >= 1;
    }

    /** Calls IChiselItem#onChisel() and sends the chisel packet for sound/animation */
    private void chiselItem(int chiseled, ItemStack target) {
        if (!worldObj.isRemote) {
            boolean breakChisel = false;
            if (((IChiselItem) inventory[CHISEL].getItem())
                .onChisel(worldObj, inventory[CHISEL], General.getVariation(target))) {
                inventory[CHISEL].setItemDamage(inventory[CHISEL].getItemDamage() + 1);
                if (inventory[CHISEL].getItemDamage() >= inventory[CHISEL].getMaxDamage()) {
                    setInventorySlotContents(CHISEL, null);
                    breakChisel = true;
                }
            }
            PacketHandler.INSTANCE.sendToDimension(
                new MessageAutoChisel(this, chiseled, true, breakChisel),
                worldObj.provider.dimensionId);
        } else {
            if (breakChisel) {
                worldObj.playSound(
                    xCoord + 0.5,
                    yCoord + 0.5,
                    zCoord + 0.5,
                    "random.break",
                    0.8F,
                    0.8F + worldObj.rand.nextFloat() * 0.4F,
                    false);
            }
            GeneralChiselClient.spawnAutoChiselFX(this, lastBase != null ? lastBase : inventory[BASE]);
            chiseling = false;
            if (lastBase != null) {
                lastBase.stackSize -= toChisel;
                if (lastBase.stackSize <= 0) {
                    lastBase = null;
                }
            }
        }
    }

    @Override
    public void writeToNBT(NBTTagCompound nbt) {
        super.writeToNBT(nbt);
        NBTTagList tags = new NBTTagList();

        for (int i = 0; i < inventory.length; i++) {
            if (inventory[i] != null) {
                NBTTagCompound data = new NBTTagCompound();
                data.setByte("Slot", (byte) i);
                inventory[i].writeToNBT(data);
                tags.appendTag(data);
            }
        }

        nbt.setTag("Items", tags);

        if (this.hasCustomInventoryName()) {
            nbt.setString("CustomName", this.name);
        }
    }

    @Override
    public int getSizeInventory() {
        return inventory.length;
    }

    @Override
    public ItemStack getStackInSlot(int slot) {
        return inventory[slot];
    }

    @Override
    public ItemStack getStackInSlotOnClosing(int slot) {
        if (inventory[slot] != null) {
            ItemStack is = inventory[slot];
            inventory[slot] = null;
            return is;
        } else return null;
    }

    @Override
    public void setInventorySlotContents(int slot, ItemStack stack) {
        inventory[slot] = stack;

        if (stack != null && stack.stackSize > getInventoryStackLimit()) {
            stack.stackSize = getInventoryStackLimit();
        }

        if (worldObj.isRemote && slot == BASE && stack != null) {
            lastBase = stack.copy();
        }

        if (!worldObj.isRemote) {
            slotChanged(slot);
        }
    }

    private void slotChanged(int slot) {
        PacketHandler.INSTANCE
            .sendToDimension(new MessageSlotUpdate(this, slot, inventory[slot]), worldObj.provider.dimensionId);
        markDirty();
    }

    @Override
    public String getInventoryName() {
        return name;
    }

    @Override
    public final boolean isUseableByPlayer(EntityPlayer player) {
        return true;
    }

    @Override
    public int getInventoryStackLimit() {
        return 64;
    }

    @Override
    public boolean hasCustomInventoryName() {
        return false;
    }

    @Override
    public int[] getAccessibleSlotsFromSide(int side) {
        return new int[] { BASE, TARGET, OUTPUT, CHISEL };
    }

    @Override
    public boolean isItemValidForSlot(int slot, ItemStack itemStack) {
        if (itemStack == null) {
            return false;
        }

        switch (slot) {
            case BASE:
            case TARGET:
                return !Carving.chisel.getItemsForChiseling(itemStack)
                    .isEmpty();
            case OUTPUT:
                return false;
            case CHISEL:
                return itemStack.getItem() instanceof IChiselItem;
            default:
                return Features.AUTO_CHISEL_UPGRADES.enabled() && itemStack.getItem() == ChiselItems.upgrade
                    && Upgrade.VALUES[slot - MIN_UPGRADE].ordinal() == itemStack.getItemDamage();
        }
    }

    @Override
    public boolean canInsertItem(int slot, ItemStack itemStack, int side) {
        return hasUpgrade(Upgrade.AUTOMATION) && (slot == BASE || slot == TARGET || slot == CHISEL);
    }

    @Override
    public boolean canExtractItem(int slot, ItemStack itemStack, int side) {
        return hasUpgrade(Upgrade.AUTOMATION) && slot == OUTPUT;
    }

    @Override
    public void openInventory() {
        ;
    }

    @Override
    public void closeInventory() {
        ;
    }

    @SideOnly(Side.CLIENT)
    public ItemStack getItemForRendering(int slot) {
        if (slot == BASE && lastBase != null) {
            return lastBase.copy();
        } else if (slot == TARGET) {
            return getTarget();
        } else if (inventory[slot] == null) {
            return null;
        } else {
            return inventory[slot].copy();
        }
    }

    @Override
    public Packet getDescriptionPacket() {
        NBTTagCompound tag = new NBTTagCompound();
        writeToNBT(tag);
        return new S35PacketUpdateTileEntity(xCoord, yCoord, zCoord, 1, tag);
    }

    @Override
    public void onDataPacket(NetworkManager net, S35PacketUpdateTileEntity packet) {
        readFromNBT(packet.func_148857_g());
    }

    public boolean hasUpgrade(Upgrade upgrade) {
        if (Features.AUTO_CHISEL_UPGRADES.enabled()) {
            ItemStack stack = inventory[MIN_UPGRADE + upgrade.ordinal()];
            if (stack != null) {
                return stack.getItem() == ChiselItems.upgrade && stack.getItemDamage() == upgrade.ordinal();
            }
            return false;
        }

        return upgrade == Upgrade.REVERSION ? false : true;
    }

    public String getSlotTooltipUnloc(int slotNumber) {
        String base = "autochisel.slot.%s.tooltip";
        String name = null;
        if (slotNumber < MIN_UPGRADE) {
            if (slotNumber == TARGET) {
                name = "target";
            } else if (slotNumber == CHISEL) {
                name = "chisel";
            }
            String unloc = name == null ? null : String.format(base, name);
            return StatCollector.translateToLocal(unloc);
        } else {
            return Upgrade.VALUES[slotNumber - MIN_UPGRADE].getLocalizedName();
        }
    }

    public void doChiselAnim(ItemStack lastChiseled, int chiseled, boolean playSound, boolean breakChisel) {
        this.lastBase = lastChiseled == null ? null : lastChiseled.copy();
        this.toChisel = chiseled;
        if (playSound) {
            this.chiseling = true;
        }
        this.breakChisel = breakChisel;
    }

    public ItemStack getLastBase() {
        return lastBase == null ? null : lastBase.copy();
    }
}
