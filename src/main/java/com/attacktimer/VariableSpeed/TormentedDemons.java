package com.attacktimer.VariableSpeed;

/*
 * Copyright (c) 2024-2026, Lexer747 <https://github.com/Lexer747>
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

import com.attacktimer.AnimationData;
import com.attacktimer.AttackProcedure;
import com.attacktimer.AttackType;
import com.attacktimer.ClientUtils.Utils;
import com.attacktimer.Spellbook;
import com.attacktimer.VariableSpeed.State.TickCount;
import com.attacktimer.WeaponType;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.NpcChanged;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.SpotanimID;

/**
 * TormentedDemons is the variable speed implementation for the "punish" attack a player can do against a
 * demon.
 *
 * https://oldschool.runescape.wiki/w/Tormented_Demon/Strategies#Fire_bombs_and_shield
 * > Within this moment of vulnerability, attacking the demon using crush weapons, heavy ranged weapons
 * > (crossbows and ballistae), or casting a spell (not from a powered staff) increases all damage dealt by
 * > X2−16, where X is the weapon's attack speed. The attack speed for this one attack is set to 4 ticks
 * > (2.4s); if multiple demons are attacking, the attack speed decreases by one tick per additional demon
 * > that is fighting the player.
 *
 * This class works by keeping a map which tracks every demon that the client is provided, then if any demon
 * triggers a spot animation matching the vulnerability animation then we store this in the map. Every attack
 * the parent {@see VariableSpeed} will call apply, in which if we are attacking a vulnerable demon we can do
 * extra checks and compute the new attack speed and show the correct tick countdown.
 */
@Slf4j
public class TormentedDemons implements IVariableSpeed
{
    private TickCount tickCount;

    TormentedDemons(TickCount tc)
    {
        this.tickCount = tc;
    }

    public int apply(final Client client, final AnimationData curAnimation, final AttackProcedure atkType,
            final Spellbook spellbook, final int damageDealt, final int lastSpecDelta, final int specChangedTick,
            final int baseSpeed, final int curSpeed)
    {
        final int targetId = Utils.getTargetId(client);
        if (!isTormentedDemon(targetId))
        {
            final NPC rejected = Utils.getTargetNPC(client);
            if (rejected != null && isDemonLike(rejected))
            {
                log.debug("TD attack [rejected: id] {}", describe(rejected));
            }
            return curSpeed;
        }
        final NPC target = Utils.getTargetNPC(client);
        if (!tormentedDemons.containsKey(target))
        {
            // This doesn't feel very likely but this is more graceful than throwing.
            log.debug("TD attack [rejected: not tracked] {}", describe(target));
            return curSpeed;
        }
        final DemonData targetDemon = tormentedDemons.get(target);
        if (!targetDemon.isVulnerable(tickCount.get()))
        {
            logAttack("not vulnerable", target, targetDemon, atkType, curSpeed);
            return curSpeed;
        }
        // The demon is vulnerable! However if it's already been attacked in a previous tick then the
        // vulnerability is moot.
        if (targetDemon.vulnConsumed(tickCount.get()))
        {
            logAttack("already consumed", target, targetDemon, atkType, curSpeed);
            return curSpeed;
        }
        // Finally the last checks, only certain attack styles and weapons can trigger the effect.
        switch (atkType)
        {
            case POWERED_STAVE:
                // Powered staves cannot trigger the effect
                // TODO edge case with harm?
                logAttack("consumed by powered stave", target, targetDemon, atkType, curSpeed);
                return curSpeed;
            case MANUAL_AUTO_CAST:
                break;
            case MELEE_OR_RANGE:
                final WeaponType wep = Utils.getWeaponType(client);
                final AttackType attkType = Utils.getAttackType(client);
                if (wep != WeaponType.HEAVY_RANGED && attkType != AttackType.CRUSH)
                {
                    // This weapon is not a heavy ranged weapon or a melee weapon set to crush
                    // so it wont trigger the shorter cooldown.
                    logAttack("consumed by wrong weapon " + wep + "/" + attkType, target, targetDemon, atkType, curSpeed);
                    return curSpeed;
                }
                break;
        }
        // All checks passed this is consuming the vulnerability, change our speed.
        //
        // TODO implement more than 1 demon cases
        logAttack("punish", target, targetDemon, atkType, curSpeed);
        if (curSpeed > 4)
        {
            return 4;
        }
        else
        {
            return curSpeed;
        }
    }

    // animNow is read live, so if it differs from the DemonData then the attack was computed before onGameTick
    // had seen the current spot animation.
    private void logAttack(final String result, final NPC target, final DemonData data, final AttackProcedure atkType,
            final int curSpeed)
    {
        log.debug("TD attack [{}] tick: {} npc: {} animNow: {} atkType: {} curSpeed: {} {}", result, tickCount.get(),
                target.getIndex(), target.hasSpotAnim(SpotanimID.LUC2_UNDEAD_DEMON_EXPLOSION_FIRE_SPOT), atkType, curSpeed,
                data);
    }

    // TEMP TD debug logging from here to the end of logNpcChanged.
    private String describe(final NPC npc)
    {
        return "tick: " + tickCount.get() + " npc: " + npc.getIndex() + " hash: " + System.identityHashCode(npc)
                + " id: " + npc.getId() + " name: " + npc.getName() + " tracked: " + tormentedDemons.containsKey(npc)
                + " mapSize: " + tormentedDemons.size();
    }

    // Wider than isTormentedDemon, also matches the quest and invisible variants.
    private static boolean isDemonLike(final NPC npc)
    {
        final String name = npc.getName();
        return isDemonLikeId(npc.getId()) || (name != null && name.contains("Tormented Demon"));
    }

    private static boolean isDemonLikeId(final int id)
    {
        return id >= NpcID.TORMENTED_DEMON_1 && id <= NpcID.INVISIBLE_TORMENTED_DEMON_QUEST_2;
    }

    // Nameless NPCs are included because they may turn into a demon later, match them up by index.
    private void logSpawn(final String event, final NPC npc)
    {
        if (npc.getName() == null || isDemonLike(npc))
        {
            log.debug("TD npc {} {}", event, describe(npc));
        }
    }

    public void logNpcChanged(final NpcChanged event)
    {
        final NPC npc = event.getNpc();
        final NPCComposition old = event.getOld();
        final int oldId = old == null ? -1 : old.getId();
        if (isDemonLike(npc) || isDemonLikeId(oldId))
        {
            log.debug("TD npc changed oldId: {} {}", oldId, describe(npc));
        }
    }

    private static boolean isTormentedDemon(int targetId)
    {
        return targetId == NpcID.TORMENTED_DEMON_1 || targetId == NpcID.TORMENTED_DEMON_2;
    }

    private Map<NPC, DemonData> tormentedDemons = new HashMap<NPC, DemonData>();

    @Override
    public void onGameTick(Client client, GameTick tick)
    {
        for (final Entry<NPC, DemonData> td : tormentedDemons.entrySet())
        {
            final boolean isVulnerable = td.getKey().hasSpotAnim(SpotanimID.LUC2_UNDEAD_DEMON_EXPLOSION_FIRE_SPOT);
            final boolean wasVulnerable = td.getValue().vulnerableAnimStart != null;
            td.getValue().update(tickCount.get(), isVulnerable);
            if (wasVulnerable != isVulnerable)
            {
                log.debug("TD anim {} tick: {} npc: {} {}", isVulnerable ? "start" : "end", tickCount.get(),
                        td.getKey().getIndex(), td.getValue());
            }
        }
    }

    @Override
    public void onNpcSpawned(final Client client, final NpcSpawned npcSpawned)
    {
        final NPC npc = npcSpawned.getNpc();
        maybeInsertDemon(npc);
        logSpawn("spawned", npc);
    }

    private void maybeInsertDemon(final NPC npc)
    {
        if (isTormentedDemon(npc.getId()))
        {
            final boolean isVulnerable = npc.hasSpotAnim(SpotanimID.LUC2_UNDEAD_DEMON_EXPLOSION_FIRE_SPOT);
            tormentedDemons.put(npc, new DemonData(tickCount.get(), isVulnerable));
        }
    }

    @Override
    public void onNpcDespawned(final Client client, final NpcDespawned npcDespawned)
    {
        final NPC npc = npcDespawned.getNpc();
        if (isTormentedDemon(npc.getId()))
        {
            tormentedDemons.remove(npc);
        }
        logSpawn("despawned", npc);
    }

    /**
     * DemonData is an internal helper class containing the last ticks in which a demon was noticed by the
     * client, the tick it was vulnerable (if ever) and the tick in which it was attacked while vulnerable.
     */
    class DemonData
    {
        // VulTicksAfterEnd is just a guess the wiki isn't clear how long this period is, from testing 10
        // ticks feels about right.
        private static final int VULN_TICKS_AFTER_END = 10;
        private Integer vulnerableAnimStart;
        private Integer vulnerableAnimFinish;
        private int attacked;

        DemonData(int tick, boolean vuln)
        {
            this.attacked = -1;
            this.update(tick, vuln);
        }

        void update(int tick, boolean vuln)
        {
            // NOTE: we can't use the chat message "The demon's spell binds you" because this doesn't trigger
            // at the start of any kill.
            if (vuln && this.vulnerableAnimStart == null)
            {
                this.vulnerableAnimStart = Integer.valueOf(tick);
                this.vulnerableAnimFinish = Integer.valueOf(tick);
                // A new vulnerability window starts unconsumed
                this.attacked = -1;
            }
            else if (vuln && this.vulnerableAnimStart != null)
            {
                this.vulnerableAnimFinish = Integer.valueOf(tick);
            }

            if (!vuln)
            {
                this.vulnerableAnimStart = null;
            }
            if (this.attacked != -1 && !isVulnerable(tick))
            {
                this.attacked = -1;
            }
        }

        boolean isVulnerable(int tick)
        {
            if (this.vulnerableAnimFinish == null)
            {
                return false;
            }
            // On the server, player actions execute before NPC actions on the same game tick.
            // Because onGameTick() updates DemonData before performAttack(), an attack on the
            // exact tick the vulnerability spotanim begins happened before the demon became vulnerable.
            if (this.vulnerableAnimStart != null && this.vulnerableAnimStart.intValue() == tick)
            {
                return false;
            }
            return (this.vulnerableAnimFinish + VULN_TICKS_AFTER_END) > tick;
        }

        // vulnConsumed returns true if the demon was already attacked during this vulnerability window,
        // false if not (or if recomputing the same attack on the same tick) and marks it consumed.
        boolean vulnConsumed(int tick)
        {
            if (this.attacked == tick || this.attacked == -1)
            {
                this.consumeVuln(tick);
                return false;
            }
            return true;
        }

        void consumeVuln(int tick)
        {
            this.attacked = tick;
        }

        @Override
        public String toString()
        {
            return "vulnerableAnimStart: " + String.valueOf(this.vulnerableAnimStart)
                    + " vulnerableAnimFinish: " + String.valueOf(this.vulnerableAnimFinish)
                    + " attacked: " + this.attacked;
        }
    }

}
