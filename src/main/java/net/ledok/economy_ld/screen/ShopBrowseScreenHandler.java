package net.ledok.economy_ld.screen;

import net.ledok.economy_ld.block.ShopBlock;
import net.ledok.economy_ld.block.ShopBlockEntity;
import net.ledok.economy_ld.shop.ShopListing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

public class ShopBrowseScreenHandler extends AbstractContainerMenu {
    /**
     * What the client gets with the open-screen packet, so its menu knows which shop it shows from the start and
     * can ignore listing syncs for any other shop (audit L15).
     */
    public record OpenData(UUID shopId, BlockPos pos) {
        public static final StreamCodec<RegistryFriendlyByteBuf, OpenData> STREAM_CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, OpenData::shopId,
                BlockPos.STREAM_CODEC, OpenData::pos,
                OpenData::new);
    }

    private final UUID shopId;
    private final boolean adminShop;
    private final boolean ownerOrOperator;
    private final BlockPos blockPos;
    private final Player player;
    private int page;
    private List<ShopListing> listings = new ArrayList<>();

    /** The client's menu, built from the open-screen packet; ownership and admin state come with the listing sync. */
    public ShopBrowseScreenHandler(int syncId, Inventory playerInventory, OpenData data) {
        this(syncId, playerInventory, data.shopId(), false, false, data.pos());
    }

    public ShopBrowseScreenHandler(int syncId, Inventory playerInventory, UUID shopId, boolean adminShop, boolean ownerOrOperator) {
        this(syncId, playerInventory, shopId, adminShop, ownerOrOperator, BlockPos.ZERO);
    }

    public ShopBrowseScreenHandler(int syncId, Inventory playerInventory, UUID shopId, boolean adminShop, boolean ownerOrOperator, BlockPos blockPos) {
        super(ModMenus.SHOP_BROWSE, syncId);
        this.shopId = shopId;
        this.adminShop = adminShop;
        this.ownerOrOperator = ownerOrOperator;
        this.blockPos = blockPos;
        this.player = playerInventory.player;
        this.page = 0;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        if (player.distanceToSqr(
                this.blockPos.getX() + 0.5,
                this.blockPos.getY() + 0.5,
                this.blockPos.getZ() + 0.5
        ) >= 64.0) {
            return false;
        }
        // On the server the menu also closes once its shop block is gone or holds another shop, so a menu can't
        // keep managing or selling into a shop that was removed. (The client's menu only measures.)
        if (player.level().isClientSide() || shopId.equals(new UUID(0L, 0L))) {
            return true;
        }
        return player.level().getBlockEntity(blockPos) instanceof ShopBlockEntity shop && shopId.equals(shop.getShopId());
    }

    public UUID getShopId() {
        return shopId;
    }

    public boolean isAdminShop() {
        return adminShop;
    }

    /**
     * On the server this is checked live against the shop block (owner, or staff node plus admin mode), so rights
     * lost while the menu is open take effect at once (audit L1). On the client it is the value from the open.
     */
    public boolean isOwnerOrOperator() {
        if (player instanceof ServerPlayer serverPlayer) {
            return serverPlayer.level().getBlockEntity(blockPos) instanceof ShopBlockEntity shop
                    && shopId.equals(shop.getShopId())
                    && ShopBlock.canManage(serverPlayer, shop);
        }
        return ownerOrOperator;
    }

    public BlockPos getBlockPos() {
        return blockPos;
    }

    public int getPage() {
        return page;
    }

    public void setPage(int page) {
        this.page = Math.max(0, page);
    }

    public void setListings(List<ShopListing> listings) {
        this.listings = new ArrayList<>(listings);
    }

    public List<ShopListing> getListings() {
        return Collections.unmodifiableList(listings);
    }
}
