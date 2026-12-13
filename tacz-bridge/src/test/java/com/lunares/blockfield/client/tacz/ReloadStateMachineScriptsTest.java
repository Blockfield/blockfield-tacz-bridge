package com.lunares.blockfield.client.tacz;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.lib.jse.JsePlatform;

class ReloadStateMachineScriptsTest {
    private static final String PACK_ROOT = "/resourcepacks/gun_scripts/assets/";

    private static Globals newGlobalsWithBaseMachines() {
        Globals g = JsePlatform.standardGlobals();
        g.set("INPUT_RELOAD", "reload");
        g.set("INPUT_CANCEL_RELOAD", "cancel_reload");
        g.set("INPUT_SHOOT", "shoot");
        g.set("INPUT_BOLT", "bolt");
        g.set("INPUT_INSPECT", "inspect");
        g.set("PLAY_ONCE_HOLD", 1);
        g.set("PLAY_ONCE_STOP", 2);
        String baseStub =
                """
                local M = {
                    STATIC_TRACK_LINE = 0,
                    GUN_KICK_TRACK_LINE = 1,
                    MAIN_TRACK = 0,
                    BASE_TRACK = 1,
                    main_track_states = {
                        start = {
                            transition = function(this, ctx, input) return nil end
                        },
                        idle = {
                            transition = function(this, ctx, input) return nil end
                        },
                        bolt = {},
                        inspect = {
                            transition = function(this, ctx, input) return nil end
                        },
                        final = {}
                    },
                    gun_kick_state = {
                        transition = function(this, ctx, input) return nil end
                    },
                    ADS_states = { normal = {} },
                    bolt_caught_states = { normal = {} },
                    over_heat_states = { normal = {} },
                    movement_track_states = { idle = {} },
                    slide_states = { normal = {} }
                }
                function M:initialize(context) end
                return M
                """;
        LuaValue preload = g.get("package").get("preload");
        preload.set("tacz_default_state_machine", g.load(baseStub, "tacz_default"));
        preload.set("tacz_manual_action_state_machine", g.load(baseStub, "tacz_manual"));
        return g;
    }

    private static LuaValue loadScript(Globals g, String relativePath) throws Exception {
        try (var in =
                ReloadStateMachineScriptsTest.class.getResourceAsStream(PACK_ROOT + relativePath)) {
            assertNotNull(in, "Missing script resource: " + relativePath);
            String src = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return g.load(src, relativePath).call();
        }
    }

    @Test
    void kar98ScopedEmptyPreBoltTacticalAndUnscopedClipMatchServerCounts() throws Exception {
        Globals g = newGlobalsWithBaseMachines();
        g.set("sm", loadScript(g, "tacz/scripts/kar98_state_machine.lua"));
        g.load(
                        """
                        local function runReload(opts)
                            local played = {}
                            local now = 1000
                            local holding = false
                            local curState = sm.main_track_states.idle
                            local popped = 0
                            local ctx = {}
                            function ctx:getTrack() return 0 end
                            function ctx:getMaxAmmoCount() return opts.maxAmmo end
                            function ctx:getAmmoCount() return opts.ammo end
                            function ctx:hasBulletInBarrel() return opts.barrel end
                            function ctx:hasAmmoToConsume() return true end
                            function ctx:getAttachment(slot) return opts.scope end
                            function ctx:getCurrentTimestamp() return now end
                            function ctx:getStateMachineParams() return {intro_shell_ejecting_time = 0.45} end
                            function ctx:popShellFrom() popped = popped + 1 end
                            function ctx:isHolding() return holding end
                            function ctx:runAnimation(name)
                                table.insert(played, {name = name, t = now - 1000})
                                holding = false
                            end
                            function ctx:trigger(input)
                                local nextState = curState.transition(sm, ctx, input)
                                if nextState ~= nil then curState = nextState end
                            end

                            sm:initialize(ctx)
                            local nextState = curState.transition(sm, ctx, INPUT_RELOAD)
                            if nextState ~= nil then
                                curState = nextState
                                if curState.entry then curState.entry(sm, ctx, INPUT_RELOAD) end
                            end
                            if curState ~= sm.main_track_states.reload then
                                return played, popped
                            end

                            -- Simulate ticks: reload_intro_empty never reports holding until 1600 ms,
                            -- while kar98_state_machine must advance to reload_loop at 750 ms.
                            if opts.simulateDeadHold then
                                now = 1500
                                curState.update(sm, ctx)
                                assert(#played == 1, "must not advance before 750 ms")
                                assert(popped == 1, "shell must eject at 450 ms")
                                now = 1750
                                curState.update(sm, ctx)
                                assert(#played == 2 and played[2].name == "reload_loop",
                                    "must start reload_loop at 750 ms without 850 ms freeze")
                            end

                            for step = 1, 20 do
                                if curState ~= sm.main_track_states.reload then break end
                                holding = true
                                now = now + 683
                                curState.update(sm, ctx)
                            end
                            assert(curState == sm.main_track_states.idle, "must return to idle")
                            return played, popped
                        end

                        -- 1. Scoped empty (0/4, !barrel): intro_empty + 5 loops + reload_end (0 phantom loops).
                        local p1, pop1 = runReload({maxAmmo = 4, ammo = 0, barrel = false, scope = "tacz:scope_98k", simulateDeadHold = true})
                        assert(#p1 == 7, "expected 7 clips (intro+5+end), got " .. #p1)
                        assert(p1[1].name == "reload_intro_empty")
                        for i = 2, 6 do assert(p1[i].name == "reload_loop") end
                        assert(p1[7].name == "reload_end")
                        assert(pop1 == 1)

                        -- 2. Scoped pre-bolt mid-mag (3/4, !barrel): intro_empty + 2 loops + reload_end.
                        local p2 = runReload({maxAmmo = 4, ammo = 3, barrel = false, scope = "tacz:scope_98k"})
                        assert(#p2 == 4, "expected 4 clips (intro+2+end), got " .. #p2)
                        assert(p2[1].name == "reload_intro_empty")
                        assert(p2[2].name == "reload_loop")
                        assert(p2[3].name == "reload_loop")
                        assert(p2[4].name == "reload_end")

                        -- 3. Scoped tactical (3/4, barrel): intro + 1 loop + reload_end.
                        local p3 = runReload({maxAmmo = 4, ammo = 3, barrel = true, scope = "tacz:scope_98k"})
                        assert(#p3 == 3, "expected 3 clips (intro+1+end), got " .. #p3)
                        assert(p3[1].name == "reload_intro")
                        assert(p3[2].name == "reload_loop")
                        assert(p3[3].name == "reload_end")

                        -- 4. Unscoped empty (0/4, !barrel): stripper clip animation directly.
                        local p4 = runReload({maxAmmo = 4, ammo = 0, barrel = false, scope = "tacz:empty"})
                        assert(#p4 == 1 and p4[1].name == "reload_empty_clip")
                        """)
                .call();
    }

    @Test
    void m1014AndBenelliPlayExactLoopCountsWithoutPhantomTrailingLoop() throws Exception {
        Globals g = newGlobalsWithBaseMachines();
        g.set("m1014", loadScript(g, "tacz/scripts/m1014_state_machine.lua"));
        g.set("benelli", loadScript(g, "elitex/scripts/pump_action_state_machine.lua"));
        g.load(
                        """
                        local function runShellMachine(sm, maxAmmo, ammo, barrel)
                            local played = {}
                            local holding = false
                            local curState = sm.main_track_states.idle
                            local ctx = {}
                            function ctx:getTrack() return 0 end
                            function ctx:getMaxAmmoCount() return maxAmmo end
                            function ctx:getAmmoCount() return ammo end
                            function ctx:hasBulletInBarrel() return barrel end
                            function ctx:hasAmmoToConsume() return true end
                            function ctx:getCurrentTimestamp() return 1000 end
                            function ctx:getStateMachineParams() return {intro_shell_ejecting_time = 0.2} end
                            function ctx:popShellFrom() end
                            function ctx:isHolding() return holding end
                            function ctx:runAnimation(name)
                                table.insert(played, name)
                                holding = false
                            end
                            function ctx:trigger(input)
                                local nextState = curState.transition(sm, ctx, input)
                                if nextState ~= nil then curState = nextState end
                            end

                            sm:initialize(ctx)
                            curState = curState.transition(sm, ctx, INPUT_RELOAD)
                            curState.entry(sm, ctx)
                            for step = 1, 20 do
                                if curState ~= sm.main_track_states.reload then break end
                                holding = true
                                curState.update(sm, ctx)
                            end
                            assert(curState == sm.main_track_states.idle)
                            return played
                        end

                        -- M1014 empty (0/6): intro_empty + 3x loop_2 + reload_end (no extra reload_loop!).
                        local mEmp = runShellMachine(m1014, 6, 0, false)
                        assert(#mEmp == 5, "m1014 empty expected 5 clips, got " .. #mEmp)
                        assert(mEmp[1] == "reload_intro_empty")
                        assert(mEmp[2] == "reload_loop_2")
                        assert(mEmp[3] == "reload_loop_2")
                        assert(mEmp[4] == "reload_loop_2")
                        assert(mEmp[5] == "reload_end")

                        -- M1014 tactical (5/6): intro + 1x loop + reload_end.
                        local mTac = runShellMachine(m1014, 6, 5, true)
                        assert(#mTac == 3, "m1014 tac expected 3 clips, got " .. #mTac)
                        assert(mTac[1] == "reload_intro")
                        assert(mTac[2] == "reload_loop")
                        assert(mTac[3] == "reload_end")

                        -- M1014 unchambered closed-bolt with rounds in mag (5/6, barrel=false):
                        -- server runs tactical reload, so animation also uses reload_intro.
                        local mUnch = runShellMachine(m1014, 6, 5, false)
                        assert(#mUnch == 3 and mUnch[1] == "reload_intro" and mUnch[2] == "reload_loop" and mUnch[3] == "reload_end")

                        -- Benelli empty (0/8): intro_empty + 8x loop + reload_end (no 9th phantom loop!).
                        local bEmp = runShellMachine(benelli, 8, 0, false)
                        assert(#bEmp == 10, "benelli empty expected 10 clips, got " .. #bEmp)
                        assert(bEmp[1] == "reload_intro_empty")
                        for i = 2, 9 do assert(bEmp[i] == "reload_loop") end
                        assert(bEmp[10] == "reload_end")

                        -- Benelli tactical (7/8): intro + 1x loop + reload_end.
                        local bTac = runShellMachine(benelli, 8, 7, true)
                        assert(#bTac == 3, "benelli tac expected 3 clips, got " .. #bTac)
                        assert(bTac[1] == "reload_intro")
                        assert(bTac[2] == "reload_loop")
                        assert(bTac[3] == "reload_end")
                        """)
                .call();
    }

    @Test
    void spas12Spaz12AndM870ScriptsStopAtExactLoopCountAndFinishMidLoopOnEmptyReserve()
            throws Exception {
        Globals g = newGlobalsWithBaseMachines();
        g.set("SEMI", 1);
        g.set("BURST", 2);
        g.set("INPUT_DRAW", "draw");
        g.set("INPUT_PUT_AWAY", "put_away");
        g.set("INPUT_FIRE_SELECT", "fire_select");
        g.set("spas12", loadScript(g, "tacz/scripts/spas_12_state_machine.lua"));
        g.set("spaz12", loadScript(g, "elitex/scripts/spaz12_state_machine.lua"));
        g.set("m870", loadScript(g, "tacz/scripts/m870_state_machine.lua"));

        g.load(
                        """
                        local printCalls = 0
                        print = function() printCalls = printCalls + 1 end

                        local function runShell(sm, maxAmmo, ammo, barrel, fireMode, reserveAfterFirstLoop)
                            local played = {}
                            local holding = false
                            local curState = sm.main_track_states.idle
                            local hasAmmo = true
                            local ctx = {}
                            function ctx:getTrack() return 0 end
                            function ctx:getMaxAmmoCount() return maxAmmo end
                            function ctx:getAmmoCount() return ammo end
                            function ctx:hasBulletInBarrel() return barrel end
                            function ctx:getFireMode() return fireMode end
                            function ctx:hasAmmoToConsume() return hasAmmo end
                            function ctx:getCurrentTimestamp() return 1000 end
                            function ctx:getStateMachineParams() return {intro_shell_ejecting_time = 0.2} end
                            function ctx:popShellFrom() end
                            function ctx:isHolding() return holding end
                            function ctx:getAimingProgress() return 0 end
                            function ctx:shouldHideCrossHair() return false end
                            function ctx:setShouldHideCrossHair() end
                            function ctx:getAttachment() return "tacz:empty" end
                            function ctx:runAnimation(name)
                                table.insert(played, name)
                                holding = false
                            end
                            function ctx:trigger(input)
                                local nextState = curState.transition(sm, ctx, input)
                                if nextState ~= nil then curState = nextState end
                            end

                            sm:initialize(ctx)
                            curState = curState.transition(sm, ctx, INPUT_RELOAD)
                            curState.entry(sm, ctx)
                            for step = 1, 20 do
                                if curState ~= sm.main_track_states.reload then break end
                                if reserveAfterFirstLoop and #played == 2 then
                                    -- Reserve hits 0 mid-loop while track is NOT holding: must NOT cut off!
                                    hasAmmo = false
                                    holding = false
                                    curState.update(sm, ctx)
                                    assert(curState == sm.main_track_states.reload,
                                        "must wait for holding before retreating on empty reserve")
                                end
                                holding = true
                                curState.update(sm, ctx)
                            end
                            assert(curState == sm.main_track_states.idle)
                            return played
                        end

                        -- spas_12 BURST empty (0/5): intro_semi + 5x loop_semi + end_semi (no 6th phantom loop!)
                        local sBurst = runShell(spas12, 5, 0, false, BURST, false)
                        assert(#sBurst == 7, "spas12 burst empty expected 7, got " .. #sBurst)
                        assert(sBurst[1] == "reload_empty_intro_semi")
                        for i = 2, 6 do assert(sBurst[i] == "reload_loop_semi") end
                        assert(sBurst[7] == "reload_end_semi")

                        -- spas_12 crosshair update must not spam print()
                        spas12.crosshair_state.update(spas12, {
                            getAimingProgress = function() return 0 end,
                            shouldHideCrossHair = function() return false end,
                            setShouldHideCrossHair = function() end
                        })
                        assert(printCalls == 0, "spas12 crosshair_state must not call print()")

                        -- spas_12 reserve exhaustion mid-loop waits until loop finishes holding
                        local sDry = runShell(spas12, 5, 0, false, SEMI, true)
                        assert(#sDry == 3 and sDry[1] == "reload_empty_intro" and sDry[2] == "reload_loop" and sDry[3] == "reload_end")

                        -- spaz12 empty (0/8): start_empty + 8x loop + finish
                        local zEmp = runShell(spaz12, 8, 0, false, BURST, false)
                        assert(#zEmp == 10, "spaz12 empty expected 10, got " .. #zEmp)
                        assert(zEmp[1] == "reload_start_empty")
                        for i = 2, 9 do assert(zEmp[i] == "reload_loop") end
                        assert(zEmp[10] == "reload_finish")

                        -- m870 empty (0/5): intro_empty + 5x loop + end
                        local mEmp = runShell(m870, 5, 0, false, SEMI, false)
                        assert(#mEmp == 7, "m870 empty expected 7, got " .. #mEmp)
                        assert(mEmp[1] == "reload_intro_empty")
                        for i = 2, 6 do assert(mEmp[i] == "reload_loop") end
                        assert(mEmp[7] == "reload_end")
                        """)
                .call();
    }

    @Test
    void hkMk23ServerScriptChambersViaRemoveAmmoAndReturnsTacticalStates() throws Exception {
        Path script =
                Path.of(
                        "../../gameplay/server/lobby/datapacks/blockfield_balance"
                                + "/data/tacz/scripts/hk_mk23_logic.lua");
        assertTrue(Files.isRegularFile(script), "Missing hk_mk23_logic.lua override: " + script);
        Globals g = JsePlatform.standardGlobals();
        g.set("SEMI", 1);
        g.set("BURST", 2);
        g.set("NOT_RELOADING", 0);
        g.set("EMPTY_RELOAD_FEEDING", 1);
        g.set("EMPTY_RELOAD_FINISHING", 2);
        g.set("TACTICAL_RELOAD_FEEDING", 3);
        g.set("TACTICAL_RELOAD_FINISHING", 4);
        g.set("script", g.load(Files.readString(script), "hk_mk23_logic.lua").call());

        g.load(
                        """
                        local params = {
                            tactical_feed = 1.1, tactical_cooldown = 1.77,
                            tactical_xmag_1_feed = 1.57, tactical_xmag_1_cooldown = 2.22,
                            tactical_xmag_2_feed = 1.77, tactical_xmag_2_cooldown = 2.43,
                            empty_pump_feed = 1.8, empty_pump_cooldown = 2.2,
                            empty_pump_xmag_1_feed = 2.07, empty_pump_xmag_1_cooldown = 2.5,
                            empty_pump_xmag_2_feed = 2.27, empty_pump_xmag_2_cooldown = 2.7,
                            empty_feed = 1.53, empty_cooldown = 2.07,
                            empty_xmag_1_feed = 1.8, empty_xmag_1_cooldown = 2.3,
                            empty_xmag_2_feed = 2.0, empty_xmag_2_cooldown = 2.53
                        }

                        local function makeApi(ammo, barrel, fireMode)
                            local api = {
                                ammo = ammo, maxAmmo = 12, barrel = barrel, fireMode = fireMode,
                                reloadTime = 0, cache = nil, removeCalls = 0, consumed = 0
                            }
                            function api:getScriptParams() return params end
                            function api:getAmmoAmount() return self.ammo end
                            function api:hasAmmoInBarrel() return self.barrel end
                            function api:getFireMode() return self.fireMode end
                            function api:getMagExtentLevel() return 0 end
                            function api:cacheScriptData(c) self.cache = c end
                            function api:getCachedScriptData() return self.cache end
                            function api:getReloadTime() return self.reloadTime end
                            function api:getNeededAmmoAmount() return self.maxAmmo - self.ammo end
                            function api:isReloadingNeedConsumeAmmo() return true end
                            function api:consumeAmmoFromPlayer(n)
                                self.consumed = self.consumed + n
                                return n
                            end
                            function api:putAmmoInMagazine(n) self.ammo = self.ammo + n end
                            function api:removeAmmoFromMagazine(n)
                                self.removeCalls = self.removeCalls + 1
                                if self.ammo >= self.maxAmmo then
                                    self.consumed = self.consumed + n
                                    return n
                                end
                                self.ammo = self.ammo - n
                                return n
                            end
                            function api:setAmmoInBarrel(v) self.barrel = v end
                            return api
                        end

                        local empSemi = makeApi(0, false, SEMI)
                        assert(script.start_reload(empSemi))
                        empSemi.reloadTime = 1000
                        local st1, rem1 = script.tick_reload(empSemi)
                        assert(st1 == EMPTY_RELOAD_FEEDING and rem1 == 800)
                        empSemi.reloadTime = 1850
                        local st2, rem2 = script.tick_reload(empSemi)
                        assert(st2 == EMPTY_RELOAD_FINISHING and rem2 == 350)
                        assert(empSemi.ammo == 12 and empSemi.barrel == true and empSemi.removeCalls == 1)
                        empSemi.reloadTime = 2200
                        assert(script.tick_reload(empSemi) == NOT_RELOADING)

                        local empBurst = makeApi(0, false, BURST)
                        assert(script.start_reload(empBurst))
                        empBurst.reloadTime = 1530
                        local stB, remB = script.tick_reload(empBurst)
                        assert(stB == EMPTY_RELOAD_FINISHING and remB == 540)
                        assert(empBurst.ammo == 12 and empBurst.barrel == true)

                        local tac = makeApi(11, true, SEMI)
                        assert(script.start_reload(tac))
                        tac.reloadTime = 500
                        local stT1, remT1 = script.tick_reload(tac)
                        assert(stT1 == TACTICAL_RELOAD_FEEDING and remT1 == 600)
                        tac.reloadTime = 1150
                        local stT2, remT2 = script.tick_reload(tac)
                        assert(stT2 == TACTICAL_RELOAD_FINISHING and remT2 == 620)
                        assert(tac.ammo == 12 and tac.barrel == true and tac.removeCalls == 0)
                        tac.reloadTime = 1770
                        assert(script.tick_reload(tac) == NOT_RELOADING)
                        """)
                .call();
    }

    @Test
    void hkMk23StateMachineAvoidsPumpStackingOnSpamAndLocksBoltInBothModes() throws Exception {
        Globals g = newGlobalsWithBaseMachines();
        g.set("SEMI", 1);
        g.set("BURST", 2);
        g.set("LOOP", 3);
        g.set("INPUT_DRAW", "draw");
        g.set("INPUT_PUT_AWAY", "put_away");
        g.set("INPUT_RUN", "run");
        g.set("INPUT_WALK", "walk");
        g.set("INPUT_IDLE", "idle");
        g.set("INPUT_BAYONET_MUZZLE", "bayonet_muzzle");
        g.set("INPUT_BAYONET_STOCK", "bayonet_stock");
        g.set("INPUT_BAYONET_PUSH", "bayonet_push");
        g.set("sm", loadScript(g, "tacz/scripts/hk_mk23_state_machine.lua"));

        g.load(
                        """
                        local played = {}
                        local stopped = {}
                        local popped = 0
                        local fireMode = SEMI
                        local ammo = 5
                        local barrel = true
                        local holdingBase = false
                        local boltState = sm.bolt_caught_states.normal
                        local mainState = sm.main_track_states.idle

                        local ctx = {}
                        function ctx:ensureTrackLineSize() end
                        function ctx:ensureTracksAmount() end
                        function ctx:getTrack(line, idx) return line * 100 + idx end
                        function ctx:findIdleTrack(line) return line * 100 end
                        function ctx:getFireMode() return fireMode end
                        function ctx:getAmmoCount() return ammo end
                        function ctx:hasBulletInBarrel() return barrel end
                        function ctx:getMagExtentLevel() return 0 end
                        function ctx:isHolding(track)
                            return holdingBase and track == ctx:getTrack(sm.STATIC_TRACK_LINE, sm.BASE_TRACK)
                        end
                        function ctx:popShellFrom() popped = popped + 1 end
                        function ctx:runAnimation(name, track, blend, playType, transition)
                            table.insert(played, {name = name, track = track, blend = blend, playType = playType, transition = transition})
                        end
                        function ctx:stopAnimation(track)
                            table.insert(stopped, track)
                        end
                        function ctx:trigger(input)
                            local nextBolt = boltState.transition(sm, ctx, input)
                            if nextBolt ~= nil then
                                boltState = nextBolt
                                if boltState.entry then boltState.entry(sm, ctx) end
                            end
                        end

                        sm:initialize(ctx)
                        sm.base_track_state.entry(sm, ctx)
                        boltState.entry(sm, ctx)

                        -- Repeated base_track_state.update frames must NOT restart static_semi.
                        holdingBase = true
                        local beforeUpdates = #played
                        sm.base_track_state.update(sm, ctx)
                        sm.base_track_state.update(sm, ctx)
                        assert(#played == beforeUpdates, "static_semi must not restart every frame")

                        -- Spamming SEMI must play shoot (0 transition) and eject shells, never shoot_pump.
                        for i = 1, 5 do
                            ammo = 5 - i
                            sm.gun_kick_state.transition(sm, ctx, INPUT_SHOOT)
                            mainState.transition(sm, ctx, INPUT_SHOOT)
                        end
                        assert(popped == 5, "SEMI shots must eject shells, got " .. tostring(popped))
                        local kickNames = {}
                        for _, p in ipairs(played) do
                            assert(p.name ~= "shoot_pump", "must never play shoot_pump during SEMI spam")
                            assert(p.name ~= "shoot_pump_hammer", "must never play shoot_pump_hammer")
                            if p.track == ctx:getTrack(sm.GUN_KICK_TRACK_LINE, 0) then
                                assert(p.transition == 0, "shoot transition must be 0")
                                table.insert(kickNames, p.name)
                            end
                        end
                        assert(#kickNames == 5)
                        assert(kickNames[1] == "shoot" and kickNames[4] == "shoot" and kickNames[5] == "shoot_last")

                        -- Empty chamber + mag locks slide back in SEMI via bolt_caught_states.
                        ammo = 0
                        barrel = false
                        boltState.update(sm, ctx)
                        assert(boltState == sm.bolt_caught_states.bolt_caught, "SEMI empty must enter bolt_caught")
                        assert(played[#played].name == "static_bolt_caught")

                        -- Empty reload in SEMI uses reload_empty (matching static_bolt_caught).
                        mainState.transition(sm, ctx, INPUT_RELOAD)
                        assert(played[#played].name == "reload_empty")

                        -- Fire-mode switch plays switch_semi once and returns to static_semi on hold.
                        fireMode = BURST
                        holdingBase = false
                        sm.base_track_state.update(sm, ctx)
                        assert(played[#played].name == "switch_semi")
                        holdingBase = true
                        sm.base_track_state.update(sm, ctx)
                        assert(played[#played].name == "static_semi")
                        local afterSwitch = #played
                        sm.base_track_state.update(sm, ctx)
                        assert(#played == afterSwitch, "must stay in LOOP static_semi after switch")
                        """)
                .call();
    }

    @Test
    void b93rShootAnimationOmitsStaticIdlePoseBonesThatStackOnBurst() throws Exception {
        try (var in =
                ReloadStateMachineScriptsTest.class.getResourceAsStream(
                        PACK_ROOT + "tacz/animations/b93r.animation.json")) {
            assertNotNull(in, "Missing b93r.animation.json override in gun_scripts");
            var root =
                    com.google.gson.JsonParser.parseString(
                                    new String(in.readAllBytes(), StandardCharsets.UTF_8))
                            .getAsJsonObject();
            var animations = root.getAsJsonObject("animations");
            var shootBones = animations.getAsJsonObject("shoot").getAsJsonObject("bones");
            assertFalse(shootBones.has("group3"), "shoot must not stack static_idle group3");
            assertFalse(shootBones.has("barrel2"), "shoot must not stack static_idle barrel2");
            var idleBones = animations.getAsJsonObject("static_idle").getAsJsonObject("bones");
            assertTrue(idleBones.has("group3"), "static_idle must keep group3 rest pose");
            assertTrue(idleBones.has("barrel2"), "static_idle must keep barrel2 rest pose");
        }
    }
}
