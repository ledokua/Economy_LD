package net.ledok.economy_ld.block;

import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.ledok.economy_ld.EconomyLdMod;
import net.ledok.economy_ld.manager.EconomyManager;
import net.ledok.economy_ld.network.ShopNetworking;
import net.ledok.economy_ld.shop.ShopListing;
import net.ledok.economy_ld.screen.ShopBrowseScreenHandler;
import net.ledok.economy_ld.util.PermissionHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.phys.BlockHitResult;

import java.util.List;
import java.util.UUID;

public class ShopBlock extends BaseEntityBlock {
    public static final MapCodec<ShopBlock> CODEC = simpleCodec(ShopBlock::new);
    /** Mail reason for stock handed back when a shop block is removed. */
    public static final String STOCK_REASON = "SHOP_REMOVED_STOCK";

    /**
     * Shop protection: only the owner — or staff with {@code economy_ld.admin.shop.break} — can break a
     * player shop, and only staff can break an admin shop. Explosions and withers are kept out by the
     * blocks' blast resistance and the {@code wither_immune} / {@code dragon_immune} tags.
     */
    public static void registerProtection() {
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
            if (!(state.getBlock() instanceof ShopBlock) || !(player instanceof ServerPlayer serverPlayer)
                    || !(blockEntity instanceof ShopBlockEntity shopBe)) {
                return true;
            }
            if (PermissionHelper.check(serverPlayer, "economy_ld.admin.shop.break", 2)) {
                return true;
            }
            boolean admin = shopBe.isAdminShop() || state.getBlock() instanceof AdminShopBlock;
            if (!admin && (shopBe.getOwnerUuid() == null || serverPlayer.getUUID().equals(shopBe.getOwnerUuid()))) {
                return true;
            }
            serverPlayer.displayClientMessage(Component.translatable(admin
                    ? "economy_ld.block.admin_shop.break_denied"
                    : "economy_ld.block.shop.break_denied"), true);
            return false;
        });
    }

    /**
     * Whether this player may manage this shop right now: the owner of a player shop, or staff with
     * {@code economy_ld.admin.shop.manage} and admin mode on for an admin shop. Used when the menu opens and
     * again on every manage packet, so losing the node or leaving admin mode takes effect at once (audit L1).
     */
    public static boolean canManage(ServerPlayer player, ShopBlockEntity shop) {
        if (shop.isAdminShop()) {
            return PermissionHelper.check(player, "economy_ld.admin.shop.manage", 2)
                    && EconomyManager.getInstance().isAdminModeActive(player.getUUID());
        }
        return player.getUUID().equals(shop.getOwnerUuid());
    }

    /** Opens the shop menu; the client gets the shop id and position with the open packet (audit L15). */
    protected static void openShopMenu(ServerPlayer player, UUID shopId, boolean adminShop, boolean ownerOrOperator, BlockPos pos) {
        BlockPos menuPos = pos.immutable();
        player.openMenu(new ExtendedScreenHandlerFactory<ShopBrowseScreenHandler.OpenData>() {
            @Override
            public ShopBrowseScreenHandler.OpenData getScreenOpeningData(ServerPlayer p) {
                return new ShopBrowseScreenHandler.OpenData(shopId, menuPos);
            }

            @Override
            public Component getDisplayName() {
                return Component.empty();
            }

            @Override
            public AbstractContainerMenu createMenu(int syncId, Inventory inventory, Player p) {
                return new ShopBrowseScreenHandler(syncId, inventory, shopId, adminShop, ownerOrOperator, menuPos);
            }
        });
        ShopNetworking.syncShop(player, shopId, adminShop, ownerOrOperator);
    }

    public ShopBlock(Properties properties) {
        super(properties);
        registerDefaultState(stateDefinition.any().setValue(HorizontalDirectionalBlock.FACING, net.minecraft.core.Direction.NORTH));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(HorizontalDirectionalBlock.FACING);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new ShopBlockEntity(pos, state);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(
                HorizontalDirectionalBlock.FACING,
                context.getHorizontalDirection().getOpposite()
        );
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(
                HorizontalDirectionalBlock.FACING,
                rotation.rotate(state.getValue(HorizontalDirectionalBlock.FACING))
        );
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state.rotate(mirror.getRotation(state.getValue(HorizontalDirectionalBlock.FACING)));
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
        if (level.isClientSide()) {
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.CONSUME;
        }

        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof ShopBlockEntity shopBe)) {
            return InteractionResult.CONSUME;
        }

        ensureShopRecord(level, pos, shopBe, serverPlayer, false, false);
        UUID shopId = shopBe.getShopId();
        boolean isAdminShop = shopBe.isAdminShop();
        boolean ownerOrOperator = canManage(serverPlayer, shopBe);

        if (shopId == null) {
            return InteractionResult.CONSUME;
        }
        openShopMenu(serverPlayer, shopId, isAdminShop, ownerOrOperator, pos);
        return InteractionResult.CONSUME;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity placer, ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        if (level.isClientSide() || !(placer instanceof ServerPlayer serverPlayer)) {
            return;
        }

        if (level.getBlockEntity(pos) instanceof ShopBlockEntity shopBe) {
            forgetCarriedShop(shopBe);
            ensureShopRecord(level, pos, shopBe, serverPlayer, false, true);
        }
    }

    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (state.is(newState.getBlock())) {
            super.onRemove(state, level, pos, newState, movedByPiston);
            return;
        }

        if (!level.isClientSide() && level.getServer() != null
                && level.getBlockEntity(pos) instanceof ShopBlockEntity shopBe && shopBe.getShopId() != null) {
            UUID shopId = shopBe.getShopId();
            UUID ownerUuid = shopBe.getOwnerUuid();
            var server = level.getServer();
            // One transaction reads and deletes the listings, so a sale racing the removal can't
            // hand out stock that is also returned.
            EconomyManager.getInstance().deleteShop(shopId).whenComplete((listings, error) -> {
                if (error != null) {
                    EconomyLdMod.LOGGER.error("Failed to delete shop {} after block removal; its listings stay in the database", shopId, error);
                    return;
                }
                EconomyManager.onServer(server, () -> returnStockToOwner(server, ownerUuid, listings));
            });
        }

        super.onRemove(state, level, pos, newState, movedByPiston);
    }

    /**
     * Gives a removed shop's stock back to its owner: into their inventory when they are online,
     * and by mail for whatever does not fit or when they are offline. Nothing is dropped in the world,
     * since whoever removed the shop is not necessarily its owner.
     */
    private static void returnStockToOwner(MinecraftServer server, UUID ownerUuid, List<ShopListing> listings) {
        if (ownerUuid == null) {
            return;
        }
        ServerPlayer owner = server.getPlayerList().getPlayer(ownerUuid);
        for (ShopListing listing : listings) {
            if (listing.stock() == null || listing.stock() <= 0 || listing.itemStack().isEmpty()) {
                continue;
            }
            long remaining = listing.stock();
            if (owner != null && owner.isAlive()) {
                int maxStack = Math.max(1, listing.itemStack().getMaxStackSize());
                while (remaining > 0) {
                    int count = (int) Math.min(remaining, maxStack);
                    ItemStack give = listing.itemStack().copyWithCount(count);
                    owner.getInventory().add(give);
                    remaining -= count - give.getCount();
                    if (!give.isEmpty()) {
                        break;
                    }
                }
            }
            while (remaining > 0) {
                int count = (int) Math.min(remaining, Integer.MAX_VALUE);
                EconomyManager.getInstance().deliverItem(ownerUuid, listing.itemStack(), count, STOCK_REASON);
                remaining -= count;
            }
        }
    }

    /**
     * A placed shop block always starts as a new shop. An item carrying block-entity data (creative pick-block with
     * data, a mod that keeps it) would otherwise bring an existing shop's id along, and placing it would hand that
     * shop — its listings, stock and income — to the placer (audit M6).
     */
    protected static void forgetCarriedShop(ShopBlockEntity shopBe) {
        shopBe.setShopId(null);
        shopBe.setOwnerUuid(null);
        shopBe.setAdminShop(false);
    }

    protected void ensureShopRecord(
            Level level,
            BlockPos pos,
            ShopBlockEntity shopBe,
            ServerPlayer player,
            boolean admin,
            boolean allowOwnerUpdate
    ) {
        if (shopBe.getShopId() == null) {
            shopBe.setShopId(UUID.randomUUID());
        }
        if (admin) {
            if (shopBe.getOwnerUuid() != null) {
                shopBe.setOwnerUuid(null);
            }
            if (!shopBe.isAdminShop()) {
                shopBe.setAdminShop(true);
            }
        } else {
            if (shopBe.isAdminShop()) {
                shopBe.setAdminShop(false);
            }
            if ((shopBe.getOwnerUuid() == null || allowOwnerUpdate) && !player.getUUID().equals(shopBe.getOwnerUuid())) {
                shopBe.setOwnerUuid(player.getUUID());
            }
        }

        // Upserted on every placement and open, not only on change: a shop block whose row went missing (a failed
        // write, a block restored by a copy tool) gets it back, instead of holding listings that belong to no shop.
        EconomyManager.getInstance().upsertShop(
                shopBe.getShopId(),
                shopBe.getOwnerUuid(),
                shopBe.isAdminShop(),
                level.dimension().location(),
                pos
        );
    }
}
