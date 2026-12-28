package com.attacktimer;

/*
 * Copyright (c) 2026, Lexer747 <https://github.com/Lexer747>
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 *    list of conditions and the following disclaimer.
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 *    this list of conditions and the following disclaimer in the documentation
 *    and/or other materials provided with the distribution.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.attacktimer.AttackTimerMetronomePlugin.AttackState;
import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import java.nio.file.Paths;
import net.runelite.api.EnumComposition;
import net.runelite.api.EnumID;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.VarPlayer;
import net.runelite.api.Varbits;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.game.ItemEquipmentStats;
import net.runelite.client.game.ItemStats;
import org.junit.Test;

public class TormentedDemonsTest extends IntegrationTests
{
    @Test
    public void PunishTest() throws Exception
    {
        // Equip a weapon which is normally MORE than 4 ticks and correct attack style
        runTest("PunishTest", 8, 0, 0, 3);
    }

    @Test
    public void PunishWastedTest() throws Exception
    {
        runTest("PunishWastedTest", 4, 0, 0, 3);
    }

    @Test
    public void PunishWastedWrongStyleTest() throws Exception
    {
        runTest("PunishWastedWrongStyleTest", 8, 0, 8, 7);
    }

    @Test
    public void secondAttackDuringSameVulnerabilityWindowIsNotPunished() throws Exception
    {
        CombatScenario s = new CombatScenario(mockedClient, mockedItemManager, mockedNpcManager, underTest);
        s.equip(4718, 7) // 7t crush weapon
                .weaponCategoryId(WeaponType.UNARMED.ordinal())
                .attackStyleIndex(0); // CRUSH

        NPC demon = s.spawnNpc(13600);
        s.targetNpc(demon);

        // Multi-tick vulnerability spotanim: starts on tick 1 and continues through tick 3
        when(demon.hasSpotAnim(2852)).thenReturn(true);
        s.tick(); // tick 1: vulnerability starts

        // Tick 2: 1st attack while spotanim is still active consumes vulnerability -> 4t punish
        s.playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH).tick();
        assertEquals(4, underTest.tickPeriod);
        // Same-tick recomputation via XP drop keeps the 4t punish
        s.fakeXp(Skill.HITPOINTS, 40);
        assertEquals(4, underTest.tickPeriod);
        s.markRendered().clearAnim();

        // Tick 3: spotanim still active (must NOT reset consumed state), then ends on tick 4
        s.tick();
        s.markRendered();
        when(demon.hasSpotAnim(2852)).thenReturn(false);
        s.ticks(3); // ticks 4, 5, 6 -> holdoff reaches 0 (ready to attack), still inside 10t window (3 + 10 > 7)
        assertEquals(0, underTest.attackDelayHoldoffTicks);

        // Tick 7: 2nd attack in the same vulnerability window must NOT receive a second 4t punish
        s.playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH).tick();
        assertSame(AttackState.DELAYED_FIRST_TICK, underTest.attackState);
        assertEquals(7, underTest.tickPeriod);
        s.markRendered().clearAnim();

        // Wait past cooldown + vulnerability expiry, then trigger a new vulnerability window -> 4t punish again
        s.ticks(10);
        when(demon.hasSpotAnim(2852)).thenReturn(true);
        s.tick();
        when(demon.hasSpotAnim(2852)).thenReturn(false);

        s.playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH).tick();
        assertEquals(4, underTest.tickPeriod);
    }

    @Test
    public void wastedWrongStyleAttackConsumesVulnerability() throws Exception
    {
        CombatScenario s = new CombatScenario(mockedClient, mockedItemManager, mockedNpcManager, underTest);
        NPC demon = s.spawnNpc(13600);
        s.targetNpc(demon);

        // Demon becomes vulnerable on tick 1
        when(demon.hasSpotAnim(2852)).thenReturn(true);
        s.tick();
        when(demon.hasSpotAnim(2852)).thenReturn(false);

        // Tick 2: attack with 4t slash weapon (wrong style) -> stays 4t, consumes vulnerability
        s.equip(4151, 4)
                .weaponCategoryId(WeaponType.WHIP.ordinal())
                .attackStyleIndex(0) // SLASH
                .playerAnim(AnimationData.MELEE_ABYSSAL_WHIP)
                .tick();
        assertEquals(4, underTest.tickPeriod);
        s.markRendered().clearAnim().ticks(3);
        assertEquals(0, underTest.attackDelayHoldoffTicks);

        // Tick 6: swap to 7t crush weapon within the same 10t window -> must NOT be punished
        s.equip(4718, 7)
                .weaponCategoryId(WeaponType.UNARMED.ordinal())
                .attackStyleIndex(0) // CRUSH
                .playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH)
                .tick();
        assertSame(AttackState.DELAYED_FIRST_TICK, underTest.attackState);
        assertEquals(7, underTest.tickPeriod);
    }

    @Test
    public void attackOnVulnerabilityStartTickDoesNotConsumeOrTriggerPunish() throws Exception
    {
        CombatScenario s = new CombatScenario(mockedClient, mockedItemManager, mockedNpcManager, underTest);
        NPC demon = s.spawnNpc(13600);
        s.targetNpc(demon);

        // Tick 1: spotanim 2852 begins on the exact same tick as a 4t non-punish attack (e.g. Scorching bow).
        // Server processes player attack before NPC action, so this must NOT consume vulnerability.
        when(demon.hasSpotAnim(2852)).thenReturn(true);
        s.equip(ItemID.SCORCHING_BOW, 5)
                .weaponCategory(WeaponType.BOW.ordinal(), "Accurate", "Ranging", "Longrange")
                .attackStyleIndex(1) // RAPID -> 4t
                .playerAnim(AnimationData.RANGED_SHORTBOW)
                .tick();
        assertEquals(4, underTest.tickPeriod);
        // Same-tick recomputation inside inPreAttackWindow() must also not consume vulnerability
        s.fakeXp(Skill.HITPOINTS, 40);
        assertEquals(4, underTest.tickPeriod);
        s.markRendered().clearAnim();

        // Tick 2: spotanim continues, then ends on tick 3; wait for cooldown to finish (ticks 3, 4, 5)
        s.tick();
        s.markRendered();
        when(demon.hasSpotAnim(2852)).thenReturn(false);
        s.ticks(3);
        assertEquals(0, underTest.attackDelayHoldoffTicks);

        // Tick 6: swap to 7t Dharok's greataxe (crush) -> vulnerability is still unconsumed, gets 4t punish
        s.equip(4718, 7)
                .weaponCategoryId(WeaponType.UNARMED.ordinal())
                .attackStyleIndex(0) // CRUSH
                .playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH)
                .tick();
        assertSame(AttackState.DELAYED_FIRST_TICK, underTest.attackState);
        assertEquals(4, underTest.tickPeriod);
        s.markRendered().clearAnim();

        // Tick 10 (still inside 2 + 10 = 12): 2nd Dharok's swing in same window must NOT get a 2nd punish
        s.ticks(3);
        assertEquals(0, underTest.attackDelayHoldoffTicks);
        s.playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH).tick();
        assertEquals(7, underTest.tickPeriod);
        s.markRendered().clearAnim();

        // Wait past cooldown + expiry, then swing a 7t crush weapon on the exact tick a new 2852 starts:
        // must stay 7t (no premature punish on the start tick) and not consume the new window.
        s.ticks(10);
        when(demon.hasSpotAnim(2852)).thenReturn(true);
        s.playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH).tick();
        assertEquals(7, underTest.tickPeriod);
        s.markRendered().clearAnim();

        when(demon.hasSpotAnim(2852)).thenReturn(false);
        s.ticks(6); // wait out 7t cooldown (still inside 10t window)
        assertEquals(0, underTest.attackDelayHoldoffTicks);
        s.playerAnim(AnimationData.MELEE_DHAROKS_GREATAXE_CRUSH).tick();
        assertEquals(4, underTest.tickPeriod);
    }

    private void runTest(String testName, int aspeed, int EQUIPPED_WEAPON_TYPE, int ATTACK_STYLE, int expected)
            throws Exception
    {
        when(mockedItemManager.getItemStats(-1))
                .thenReturn(new ItemStats(true, 0, 0, ItemEquipmentStats.builder().aspeed(aspeed).build()));
        // Use weapon style specified by the test
        when(mockedClient.getVarbitValue(Varbits.EQUIPPED_WEAPON_TYPE)).thenReturn(EQUIPPED_WEAPON_TYPE);
        when(mockedClient.getVarpValue(VarPlayer.ATTACK_STYLE)).thenReturn(ATTACK_STYLE);
        // -- Attack Styles
        EnumComposition mockedWeaponEnum = mock(EnumComposition.class);
        when(mockedClient.getEnum(EnumID.WEAPON_STYLES)).thenReturn(mockedWeaponEnum);
        when(mockedWeaponEnum.getIntValue(0)).thenReturn(-1);

        Player player = pluginMockSetup();

        ByteArrayDataOutput channel = ByteStreams.newDataOutput();
        underTest.writeState(channel);

        // Trigger the td spot animation so the next punish attack should be 4 ticks
        when(td.hasSpotAnim(2852)).thenReturn(true);
        // Tell the client a tick has occurred
        onGameTick(channel);
        assertSame(AttackState.NOT_ATTACKING, underTest.attackState);
        // reset the animation (it does last longer than a tick but a tick should be all the client needs)
        when(td.hasSpotAnim(2852)).thenReturn(false);
        // finally "do an attack" and see if the plugin correctly noticed that this is a punish
        when(player.getAnimation()).thenReturn(AnimationData.MELEE_GENERIC_SLASH.animationId);
        onGameTick(channel);

        assertSame(AttackState.DELAYED_FIRST_TICK, underTest.attackState);
        assertEquals(expected, underTest.attackDelayHoldoffTicks);

        performStateVerificationOrUpdate(channel, Paths.get(TESTDATA + testName + ".txt"));
    }

    @Override
    public Player pluginMockSetup() throws Exception
    {
        // Create player
        Player mockedPlayer = mock(Player.class);
        when(mockedPlayer.getAnimation()).thenReturn(-1);

        // Create the tormented demon
        td = mock(NPC.class);
        int mockedNpcId = 13600;
        setNPCMock(td, mockedNpcId);

        // set the player as "attacking" the NPC
        when(mockedClient.getLocalPlayer()).thenReturn(mockedPlayer);
        when(mockedPlayer.getInteracting()).thenReturn(td);

        // need some extra mocks to stop the plugin running into an exception on the
        // client APIs
        // -- Mock World
        WorldView mockedWorldView = mock(WorldView.class);
        int mockedPlane = 0;
        LocalPoint localPoint = new LocalPoint(0, 0, mockedPlane);
        when(mockedPlayer.getLocalLocation()).thenReturn(localPoint);
        when(mockedClient.getTopLevelWorldView()).thenReturn(mockedWorldView);
        when(mockedClient.getWorldView(0)).thenReturn(mockedWorldView);
        when(mockedWorldView.getPlane()).thenReturn(mockedPlane);
        // -- NPCs

        // Finally turn the plugin "on" (startUp resets all instance state)
        underTest.startUp();

        // Only spawn the demon once the plugin is on.
        underTest.onNpcSpawned(new NpcSpawned(td));
        return mockedPlayer;
    }

    protected NPC td;
}
