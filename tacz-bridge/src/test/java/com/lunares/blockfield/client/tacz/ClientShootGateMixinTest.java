package com.lunares.blockfield.client.tacz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.item.IAmmo;
import com.tacz.guns.api.item.IAmmoBox;
import com.tacz.guns.api.item.IGun;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import net.minecraft.SharedConstants;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ClientShootGateMixinTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static int invokeInventoryAmmoCount(LocalPlayer player, IGun gun, ItemStack gunStack)
            throws Exception {
        Method helper =
                ClientShootGateMixin.class.getDeclaredMethod(
                        "blockfield$inventoryAmmoCount",
                        LocalPlayer.class,
                        IGun.class,
                        ItemStack.class);
        assertTrue(
                Modifier.isPrivate(helper.getModifiers())
                        && Modifier.isStatic(helper.getModifiers()),
                "Mixin helpers must be private static");
        helper.setAccessible(true);
        return (int) helper.invoke(null, player, gun, gunStack);
    }

    private static LocalPlayer mockPlayer(boolean needCheckAmmo) {
        LocalPlayer player =
                IGunOperator.class.isAssignableFrom(LocalPlayer.class)
                        ? mock(LocalPlayer.class)
                        : mock(
                                LocalPlayer.class,
                                withSettings().extraInterfaces(IGunOperator.class));
        when(((IGunOperator) player).needCheckAmmo()).thenReturn(needCheckAmmo);
        return player;
    }

    @Test
    void countsLooseInventoryOffhandAmmoBoxesDummyUnlimitedAndClampsOverflow() throws Exception {
        LocalPlayer player = mockPlayer(true);
        Inventory inventory = new Inventory(player);
        when(player.getInventory()).thenReturn(inventory);

        IGun gun = mock(IGun.class);
        ItemStack gunStack = mock(ItemStack.class);
        when(gun.useInventoryAmmo(gunStack)).thenReturn(true);
        when(gun.useDummyAmmo(gunStack)).thenReturn(false);

        // Empty inventory -> 0.
        assertEquals(0, invokeInventoryAmmoCount(player, gun, gunStack));

        // Loose matching IAmmo across main inventory + offhand; non-matching ammo ignored.
        Item matchingAmmo = mock(Item.class, withSettings().extraInterfaces(IAmmo.class));
        Item otherAmmo = mock(Item.class, withSettings().extraInterfaces(IAmmo.class));
        ItemStack stackA = mock(ItemStack.class);
        when(stackA.isEmpty()).thenReturn(false);
        when(stackA.getItem()).thenReturn(matchingAmmo);
        when(stackA.getCount()).thenReturn(48);
        when(((IAmmo) matchingAmmo).isAmmoOfGun(gunStack, stackA)).thenReturn(true);

        ItemStack stackB = mock(ItemStack.class);
        when(stackB.isEmpty()).thenReturn(false);
        when(stackB.getItem()).thenReturn(matchingAmmo);
        when(stackB.getCount()).thenReturn(12);
        when(((IAmmo) matchingAmmo).isAmmoOfGun(gunStack, stackB)).thenReturn(true);

        ItemStack offhandStack = mock(ItemStack.class);
        when(offhandStack.isEmpty()).thenReturn(false);
        when(offhandStack.getItem()).thenReturn(matchingAmmo);
        when(offhandStack.getCount()).thenReturn(2);
        when(((IAmmo) matchingAmmo).isAmmoOfGun(gunStack, offhandStack)).thenReturn(true);

        ItemStack wrongStack = mock(ItemStack.class);
        when(wrongStack.isEmpty()).thenReturn(false);
        when(wrongStack.getItem()).thenReturn(otherAmmo);
        when(wrongStack.getCount()).thenReturn(30);
        when(((IAmmo) otherAmmo).isAmmoOfGun(gunStack, wrongStack)).thenReturn(false);

        inventory.items.set(2, stackA);
        inventory.items.set(3, stackB);
        inventory.items.set(4, wrongStack);
        inventory.offhand.set(0, offhandStack);
        assertEquals(62, invokeInventoryAmmoCount(player, gun, gunStack));

        // Non-empty IAmmoBox adds its ammo count; empty box contributes 0.
        Item boxItem = mock(Item.class, withSettings().extraInterfaces(IAmmoBox.class));
        ItemStack boxStack = mock(ItemStack.class);
        when(boxStack.isEmpty()).thenReturn(false);
        when(boxStack.getItem()).thenReturn(boxItem);
        when(((IAmmoBox) boxItem).isAmmoBoxOfGun(gunStack, boxStack)).thenReturn(true);
        when(((IAmmoBox) boxItem).getAmmoCount(boxStack)).thenReturn(0);
        inventory.items.set(5, boxStack);
        assertEquals(62, invokeInventoryAmmoCount(player, gun, gunStack));

        when(((IAmmoBox) boxItem).getAmmoCount(boxStack)).thenReturn(25);
        assertEquals(87, invokeInventoryAmmoCount(player, gun, gunStack));

        // Creative ammo box returns Integer.MAX_VALUE - 1 (safe against +1 barrel addition).
        when(((IAmmoBox) boxItem).isCreative(boxStack)).thenReturn(true);
        int creativeCount = invokeInventoryAmmoCount(player, gun, gunStack);
        assertEquals(Integer.MAX_VALUE - 1, creativeCount);
        assertTrue(creativeCount + 1 > 0, "must not overflow when +hasAmmoInBarrel is added");

        // Dummy ammo gun reads dummy amount directly and ignores inventory.
        when(gun.useDummyAmmo(gunStack)).thenReturn(true);
        when(gun.getDummyAmmoAmount(gunStack)).thenReturn(0);
        assertEquals(0, invokeInventoryAmmoCount(player, gun, gunStack));
        when(gun.getDummyAmmoAmount(gunStack)).thenReturn(17);
        assertEquals(17, invokeInventoryAmmoCount(player, gun, gunStack));

        // Overflow clamping when huge stacks sum past Integer.MAX_VALUE.
        when(gun.useDummyAmmo(gunStack)).thenReturn(false);
        when(((IAmmoBox) boxItem).isCreative(boxStack)).thenReturn(false);
        when(((IAmmoBox) boxItem).getAmmoCount(boxStack)).thenReturn(Integer.MAX_VALUE - 10);
        assertEquals(Integer.MAX_VALUE - 1, invokeInventoryAmmoCount(player, gun, gunStack));

        // !needCheckAmmo() returns Integer.MAX_VALUE - 1 even with empty inventory.
        LocalPlayer creativePlayer = mockPlayer(false);
        when(creativePlayer.getInventory()).thenReturn(new Inventory(creativePlayer));
        assertEquals(
                Integer.MAX_VALUE - 1, invokeInventoryAmmoCount(creativePlayer, gun, gunStack));
    }
}
