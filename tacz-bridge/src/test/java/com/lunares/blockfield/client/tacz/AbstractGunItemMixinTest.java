package com.lunares.blockfield.client.tacz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.lunares.blockfield.client.combat.TaczWeaponReady;
import com.lunares.blockfield.network.packet.WeaponReadyRequestC2SPacket;
import com.lunares.blockfield.network.packet.WeaponReadyS2CPacket;
import com.lunares.blockfield.taczbridge.BridgeVestAmmo;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import com.tacz.guns.api.item.gun.AbstractGunItem;
import com.tacz.guns.resource.index.CommonGunIndex;
import com.tacz.guns.resource.pojo.data.gun.Bolt;
import com.tacz.guns.resource.pojo.data.gun.GunData;
import com.tacz.guns.resource.pojo.data.gun.GunReloadData;
import com.tacz.guns.util.AttachmentDataUtils;
import java.lang.reflect.Method;
import java.util.Optional;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.SharedConstants;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AbstractGunItemMixinTest {
    private static final long MS = 1_000_000L;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void resetBefore() {
        TaczWeaponReady.reset();
    }

    @AfterEach
    void resetAfter() {
        TaczWeaponReady.reset();
    }

    private static boolean invokeCanReload(
            AbstractGunItem self, LocalPlayer player, ItemStack gunStack) throws Exception {
        Method helper =
                AbstractGunItemMixin.class.getDeclaredMethod(
                        "blockfield$canReloadWithPredictedAmmo",
                        AbstractGunItem.class,
                        LocalPlayer.class,
                        ItemStack.class);
        assertTrue(
                java.lang.reflect.Modifier.isPrivate(helper.getModifiers()),
                "Mixin requires private static helpers");
        helper.setAccessible(true);
        return (boolean) helper.invoke(null, self, player, gunStack);
    }

    @Test
    void checksVanillaInventoryAmmoBoxesInfiniteDummyAndRejectsInventoryFeedAndManualBolt()
            throws Exception {
        try (var network = mockStatic(ClientPlayNetworking.class);
                var timeless = mockStatic(TimelessAPI.class);
                var attUtils = mockStatic(AttachmentDataUtils.class);
                var vestAmmo = mockStatic(BridgeVestAmmo.class)) {
            network.when(() -> ClientPlayNetworking.canSend(WeaponReadyRequestC2SPacket.TYPE))
                    .thenReturn(true);

            LocalPlayer player = mock(LocalPlayer.class);
            Inventory inventory = new Inventory(player);
            when(player.getInventory()).thenReturn(inventory);
            AbstractGunItem gun = mock(AbstractGunItem.class);

            ResourceLocation hkId = ResourceLocation.fromNamespaceAndPath("tacz", "hk416d");
            ItemStack hkStack = mock(ItemStack.class);
            GunReloadData reloadData = mock(GunReloadData.class);
            when(reloadData.isInfinite()).thenReturn(false);
            GunData hkData = mock(GunData.class);
            when(hkData.getBolt()).thenReturn(Bolt.CLOSED_BOLT);
            when(hkData.getReloadData()).thenReturn(reloadData);
            CommonGunIndex hkIndex = mock(CommonGunIndex.class);
            when(hkIndex.getGunData()).thenReturn(hkData);
            timeless.when(() -> TimelessAPI.getCommonGunIndex(hkId))
                    .thenReturn(Optional.of(hkIndex));
            attUtils.when(() -> AttachmentDataUtils.getAmmoCountWithAttachment(hkStack, hkData))
                    .thenReturn(30);
            when(gun.getGunId(hkStack)).thenReturn(hkId);
            when(gun.getCurrentAmmoCount(hkStack)).thenReturn(30);
            when(gun.useInventoryAmmo(hkStack)).thenReturn(false);
            when(gun.useDummyAmmo(hkStack)).thenReturn(false);
            vestAmmo.when(() -> BridgeVestAmmo.hasAmmoFor(player, hkStack)).thenReturn(false);

            // Commit 1 shot from full mag during stall -> predicted mag is 29 < 30.
            TaczWeaponReady.onDrawToGun("tacz:hk416d@0", 0L, 0L);
            int readyFlags =
                    WeaponReadyS2CPacket.FLAG_ACCEPTED
                            | WeaponReadyS2CPacket.FLAG_BULLET_IN_BARREL
                            | WeaponReadyS2CPacket.FLAG_HAS_AMMO;
            TaczWeaponReady.onReady(new WeaponReadyS2CPacket(1, 0, 30, readyFlags), 50L * MS);
            assertTrue(TaczWeaponReady.tryCommitScheduledShot(100L * MS, 1, 63L, 1, false) > 0);

            // Empty inventory and no vest ammo -> false.
            assertFalse(invokeCanReload(gun, player, hkStack));

            // Loose IAmmo in vanilla inventory -> true (even though hasInventoryAmmo is false).
            Item ammoItem = mock(Item.class, withSettings().extraInterfaces(IAmmo.class));
            ItemStack ammoStack = mock(ItemStack.class);
            when(ammoStack.isEmpty()).thenReturn(false);
            when(ammoStack.getItem()).thenReturn(ammoItem);
            when(((IAmmo) ammoItem).isAmmoOfGun(hkStack, ammoStack)).thenReturn(true);
            inventory.items.set(0, ammoStack);
            assertTrue(invokeCanReload(gun, player, hkStack));

            // Empty IAmmoBox in inventory -> false; non-empty IAmmoBox -> true.
            Item boxItem = mock(Item.class, withSettings().extraInterfaces(IAmmoBox.class));
            ItemStack boxStack = mock(ItemStack.class);
            when(boxStack.isEmpty()).thenReturn(false);
            when(boxStack.getItem()).thenReturn(boxItem);
            when(((IAmmoBox) boxItem).isAmmoBoxOfGun(hkStack, boxStack)).thenReturn(true);
            when(((IAmmoBox) boxItem).getAmmoCount(boxStack)).thenReturn(0);
            inventory.items.set(0, boxStack);
            assertFalse(invokeCanReload(gun, player, hkStack));
            when(((IAmmoBox) boxItem).getAmmoCount(boxStack)).thenReturn(15);
            assertTrue(invokeCanReload(gun, player, hkStack));

            // Dummy ammo gun respects dummy amount strictly without falling through to inventory.
            when(gun.useDummyAmmo(hkStack)).thenReturn(true);
            when(gun.getDummyAmmoAmount(hkStack)).thenReturn(0);
            assertFalse(invokeCanReload(gun, player, hkStack));
            when(gun.getDummyAmmoAmount(hkStack)).thenReturn(5);
            assertTrue(invokeCanReload(gun, player, hkStack));

            // Infinite reload gun -> true even with empty inventory and dummy=0.
            inventory.items.set(0, ItemStack.EMPTY);
            when(gun.getDummyAmmoAmount(hkStack)).thenReturn(0);
            when(reloadData.isInfinite()).thenReturn(true);
            assertTrue(invokeCanReload(gun, player, hkStack));

            // FeedType.INVENTORY gun -> always false.
            when(gun.useInventoryAmmo(hkStack)).thenReturn(true);
            assertFalse(invokeCanReload(gun, player, hkStack));

            // Manual-action full+1 chamber shot in flight -> predicted mag stays 5/5 -> false.
            when(reloadData.isInfinite()).thenReturn(false);
            when(gun.useInventoryAmmo(hkStack)).thenReturn(false);
            when(gun.useDummyAmmo(hkStack)).thenReturn(false);
            when(hkData.getBolt()).thenReturn(Bolt.MANUAL_ACTION);
            attUtils.when(() -> AttachmentDataUtils.getAmmoCountWithAttachment(hkStack, hkData))
                    .thenReturn(5);
            when(gun.getCurrentAmmoCount(hkStack)).thenReturn(5);
            vestAmmo.when(() -> BridgeVestAmmo.hasAmmoFor(player, hkStack)).thenReturn(true);
            TaczWeaponReady.onDrawToGun("tacz:m700@0", 0L, 1_000L * MS);
            int m700Seq = TaczWeaponReady.activeGunSeq();
            TaczWeaponReady.onReady(
                    new WeaponReadyS2CPacket(
                            m700Seq, 0, 5, readyFlags | WeaponReadyS2CPacket.FLAG_MANUAL_BOLT),
                    1_050L * MS);
            assertTrue(
                    TaczWeaponReady.tryCommitScheduledShot(1_100L * MS, m700Seq, 500L, 1, true)
                            > 0);
            assertFalse(invokeCanReload(gun, player, hkStack));
        }
    }
}
