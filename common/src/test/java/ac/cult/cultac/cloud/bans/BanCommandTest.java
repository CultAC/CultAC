package ac.cult.cultac.cloud.bans;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import ac.cult.cultac.cloud.bans.StaffBans.Term;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class BanCommandTest {
    private static final UUID PLAYER = UUID.fromString("6a1f3c2e-5b4d-4e8f-9a0b-1c2d3e4f5a6b");
    private static final String ID = "0f0e0d0c-0b0a-4908-8706-050403020100";

    private static StaffBans.Ban ban(String name, String reason, Long seconds, String staff) {
        return ban(name, reason, seconds, staff, null, null);
    }

    private static StaffBans.Ban ban(
            String name, String reason, Long seconds, String staff, String staffUuid, String evidence) {
        return new StaffBans.Ban(
                ID,
                PLAYER,
                name,
                reason,
                "killaura",
                "Kill Aura",
                seconds,
                staff,
                0,
                "https://panel/players/" + PLAYER,
                staffUuid,
                evidence);
    }

    @Test
    void everyPlaceholderIsFilled() {
        String command = BanCommand.fill(
                "tempban %player% %duration% %reason% [%cheat%/%cheat_id%] %seconds%s by %staff% #%ban_id% %link% %uuid%",
                ban("Notch", "flying around", 43200L, "Mod One"));
        assertEquals(
                "tempban Notch 12h flying around [Kill Aura/killaura] 43200s by Mod One #" + ID
                        + " https://panel/players/" + PLAYER + " " + PLAYER,
                command);
    }

    @Test
    void aGameplayBanLeavesOutTheCheat() {
        StaffBans.Ban gameplay =
                new StaffBans.Ban(
                        ID, PLAYER, "Notch", "griefing", null, null, null, "Mod", 0, "https://panel/x", null, null);
        assertEquals("ban Notch griefing", BanCommand.fill("ban %player% %reason% [%cheat%|%cheat_id%]", gameplay));
        assertEquals("", BanCommand.values(gameplay).get("cheat"));
        assertEquals("", BanCommand.values(gameplay).get("cheat_id"));
    }

    @Test
    void reasonAndStaffKeepTwoHundredCharacters() {
        String reason = "r".repeat(500);
        String staff = "s".repeat(300);
        String command = BanCommand.fill("%reason%|%staff%", ban("Notch", reason, null, staff));
        assertEquals("r".repeat(200) + "|" + "s".repeat(200), command);
    }

    @Test
    void anUnsafeOrMissingNameFallsBackToTheUuid() {
        assertEquals("ban " + PLAYER, BanCommand.fill("ban %player%", ban("Notch Two", "r", null, "s")));
        assertEquals("ban " + PLAYER, BanCommand.fill("ban %player%", ban("Notch;op", "r", null, "s")));
        assertEquals("ban " + PLAYER, BanCommand.fill("ban %player%", ban(null, "r", null, "s")));
        assertEquals("ban *Bedrock.Name-1_", BanCommand.fill("ban %player%", ban("*Bedrock.Name-1_", "r", null, "s")));
    }

    @Test
    void aStaffNameNeverReadsAsAKey() {
        assertEquals(
                "gban by=Alice reasonx reason=r",
                BanCommand.fill("gban by=%staff% reason=%reason%", ban("Notch", "r", null, "Alice reason=x")));
        assertEquals("by='-x a b", BanCommand.fill("by=%staff%", ban("Notch", "r", null, "=-x = a == b")));
    }

    private static StaffBans.Ban hostile(String cheat, String cheatName, String link) {
        return new StaffBans.Ban(
                ID, PLAYER, "Notch", "r", cheat, cheatName, null, "Mod", 0, link, null, null);
    }

    @Test
    void noTextButTheReasonCanInjectAKey() {
        for (String space : new String[] {" ", " ", " ", "　", " "}) {
            String injected = "Fly" + space + "reason=forged";
            assertEquals(
                    "gban cheat=Fly reasonforged id=fly reasonforged link=https://p.example/xreason=forged reason=r",
                    BanCommand.fill(
                            "gban cheat=%cheat% id=%cheat_id% link=%link% reason=%reason%",
                            hostile(
                                    "fly" + space + "reason=forged",
                                    injected,
                                    "https://p.example/x" + space + "reason=forged")),
                    "space U+" + Integer.toHexString(space.charAt(0)));
        }
    }

    @Test
    void valuesAreNotExpandedAgainAndUnknownPlaceholdersStay() {
        assertEquals(
                "ban Notch %uuid% %unknown%",
                BanCommand.fill("/ban %player% %reason% %unknown%", ban("Notch", "%uuid%", null, "s")));
    }

    private static StaffBans.Ban v2(
            Term term, Long seconds, String duration, String reason, String reasonLabel, String silentFlag) {
        return new StaffBans.Ban(
                ID,
                PLAYER,
                "Notch",
                reason,
                "killaura",
                "Kill Aura",
                seconds,
                "Mod",
                0,
                "https://panel/players/" + PLAYER,
                null,
                null,
                term,
                duration,
                reasonLabel,
                silentFlag);
    }

    private static String refusal(String template, StaffBans.Ban ban) {
        return assertThrows(BanCommand.Refused.class, () -> BanCommand.fill(template, ban))
                .getMessage();
    }

    @Test
    void aMissingReasonLabelIsTheReasonAndOneSentIsCleanedLikeIt() {
        assertEquals(
                "ban Notch fly hacks", BanCommand.fill("ban %player% %reason_label%", ban("Notch", "fly hacks", null, "s")));
        assertEquals(
                "ban Notch '-x typedline", BanCommand.fill(
                        "ban %player% %reason_label%", v2(Term.PERMANENT, null, null, "r", "  -x typed\nline ", "")));
        assertEquals(
                "l".repeat(BanCommand.MAX_TEXT),
                BanCommand.fill("%reason_label%", v2(Term.PERMANENT, null, null, "r", "l".repeat(300), "")));
    }

    @Test
    void aPermanentBanSendsThePolicyTokenAsItsDuration() {
        String template = "ban %player% %duration% seconds=%seconds% %reason%";
        assertEquals("ban Notch perm r", BanCommand.fill(template, v2(Term.PERMANENT, null, "perm", "r", null, "")));
        assertEquals("ban Notch r", BanCommand.fill(template, v2(Term.PERMANENT, null, "", "r", null, "")));
        assertEquals("ban Notch r", BanCommand.fill(template, v2(Term.PERMANENT, null, null, "r", null, "")));
    }

    @Test
    void aBanWhoseLengthTheServerDecidesLeavesOutDurationAndSeconds() {
        StaffBans.Ban ban = v2(Term.SERVER, null, "30d", "exploiting", "Exploit abuse", "");
        assertEquals(
                "tempban Notch exploiting", BanCommand.fill("tempban %player% %duration% s=%seconds% %reason%", ban));
    }

    @Test
    void aTimedBanTakesTheServiceLengthWhenItIsATokenElseFormatsItsSeconds() {
        String template = "tempban %player% %duration% %seconds%";
        assertEquals("tempban Notch 1w 604800", BanCommand.fill(template, v2(Term.TIMED, 604800L, "1w", "r", null, "")));
        for (String unusable : new String[] {null, "", "7 d;op", "x".repeat(33)}) {
            assertEquals(
                    "tempban Notch 7d 604800",
                    BanCommand.fill(template, v2(Term.TIMED, 604800L, unusable, "r", null, "")),
                    String.valueOf(unusable));
        }
    }

    @Test
    void aWordWhosePlaceholderFillsEmptyIsLeftOutWhole() {
        StaffBans.Ban ban = v2(Term.PERMANENT, null, null, "", null, "");
        assertEquals(
                "ban Notch --flag %unknown%x",
                BanCommand.fill(
                        "ban %player% --sender=%staff_uuid% %silent% --flag %reason%:%unknown% %unknown%x [%duration%]",
                        ban));
    }

    @Test
    void aValueThatWouldAddAFlagIsRefused() {
        assertEquals(
                "%reason% has a flag word (- and a letter)",
                refusal("ban %player% %reason%", ban("Notch", "hacking -s", null, "s")));
        assertEquals(
                "%reason% has a flag word (- and a letter)",
                refusal("ban %player% %reason%", ban("Notch", "hacking\u00A0-s", null, "s")));
        assertEquals(
                "%reason_label% has a flag word (- and a letter)",
                refusal(
                        "ban %player% %reason_label%",
                        v2(Term.PERMANENT, null, null, "other", "Other --sender=Console", "")));
        assertEquals(
                "%staff% has a flag word (- and a letter)", refusal("ban %player% by %staff%", ban("Notch", "r", null, "Mod -p")));
        assertEquals(
                "%cheat% has a flag word (- and a letter)",
                refusal("ban %player% %cheat%", hostile("killaura", "Kill -Aura", "https://p.example/x")));
    }

    @Test
    void aReasonStartingWithALengthOrServerWordIsRefused() {
        String template = "ban %player% %reason%";
        for (String reason : List.of("7d fly", "1h30m", "2Weeks x", "server:lobby fly", "SERVER:all")) {
            assertEquals(
                    "%reason% starts with a length or a server: word",
                    refusal(template, ban("Notch", reason, null, "s")),
                    reason);
        }
        assertEquals(
                "%reason_label% starts with a length or a server: word",
                refusal("ban %player% %reason_label%", ban("Notch", "30d", null, "s")));
        assertEquals(
                "ban Notch 30 Days of fly",
                BanCommand.fill("ban %player% %reason_label%", v2(Term.PERMANENT, null, null, "30d", "30 Days of fly", "")));
        for (String reason : List.of("fly 7d", "7 days", "d7", "x server:lobby", "7dx")) {
            assertEquals("ban Notch " + reason, BanCommand.fill(template, ban("Notch", reason, null, "s")), reason);
        }
    }

    @Test
    void reasonStaffAndCheatLoseTagsAndFormatCodes() {
        StaffBans.Ban ban = new StaffBans.Ban(
                ID,
                PLAYER,
                "Notch",
                "<red>fly</red> &chacks §lnow",
                "killaura",
                "Kill <b>Aura",
                null,
                "&4Mod",
                0,
                null,
                null,
                null);
        assertEquals(
                "ban Notch red>fly/red> chacks lnow Kill b>Aura 4Mod",
                BanCommand.fill("ban %player% %reason% %cheat% %staff%", ban));
        assertEquals(
                "ban Notch fly & hacks, 50% (really)!",
                BanCommand.fill("ban %player% %reason%", ban("Notch", "fly & hacks, 50% (really)!", null, "s")));
    }

    @Test
    void aFormatCodeThatOtherRemovalsExposeIsDroppedToo() {
        StaffBans.Ban ban = new StaffBans.Ban(
                ID,
                PLAYER,
                "Notch",
                "​&c3d fly",
                "killaura",
                "Kill &4Aura",
                null,
                "&=c Mod​",
                0,
                null,
                null,
                null);
        assertEquals("ban Notch c3d fly Kill 4Aura c Mod", BanCommand.fill("ban %player% %reason% %cheat% %staff%", ban));
        assertEquals("ban Notch '73d", BanCommand.fill("ban %player% %reason%", ban("Notch", "​&73d", null, "s")));
        assertEquals(
                "ban Notch '-s x", BanCommand.fill("ban %player% %reason%", ban("Notch", "​<-s x", null, "s")));
    }

    @Test
    void aReasonWithANameEqualsWordIsRefusedOnlyInAKeyValueTemplate() {
        String keyed = "gban target=%uuid% by=%staff% reason=%reason%";
        assertEquals(
                "%reason% has a name= word, which this key=value command would read as an option",
                refusal(keyed, ban("Notch", "x target=" + PLAYER, null, "s")));
        assertEquals(
                "%reason% has a name= word, which this key=value command would read as an option",
                refusal(keyed, ban("Notch", "_a-1=b", null, "s")));
        assertEquals(
                "%reason_label% has a name= word, which this key=value command would read as an option",
                refusal(
                        "gban target=%uuid% label=%reason_label%",
                        v2(Term.PERMANENT, null, null, "other", "Other by=Console", "")));
        assertEquals(
                "gban target=" + PLAYER + " by=s reason=2+2=4 x = y",
                BanCommand.fill(keyed, ban("Notch", "2+2=4 x = y", null, "s")));
        assertEquals(
                "ban Notch x target=forged", BanCommand.fill("ban %player% %reason%", ban("Notch", "x target=forged", null, "s")));
    }

    @Test
    void onlyThePlaceholdersATemplateUsesAreCheckedAndALeadingDashIsQuoted() {
        assertEquals("ban Notch", BanCommand.fill("ban %player%", ban("Notch", "hacking -s", null, "Mod -p")));
        assertEquals("ban Notch '-s hacking", BanCommand.fill("ban %player% %reason%", ban("Notch", "-s hacking", null, "s")));
    }

    @Test
    void aBareDashOrANegativeNumberIsNotAFlag() {
        assertEquals("ban Notch -1", BanCommand.fill("ban %player% %duration%", v2(Term.PERMANENT, null, "-1", "r", null, "")));
        assertEquals(
                "ban Notch fly - see replay",
                BanCommand.fill("ban %player% %reason%", ban("Notch", "fly - see replay", null, "s")));
        assertEquals(
                "%reason% has a flag word (- and a letter)",
                refusal("ban %player% %reason%", ban("Notch", "fly -s", null, "s")));
    }

    @Test
    void aCommandThatFillsToNothingIsRefused() {
        assertEquals("the command is empty once filled", refusal("%reason%", ban("Notch", "", null, "s")));
        assertEquals("the command is empty once filled", refusal("/ %silent%", ban("Notch", "r", null, "s")));
    }
}
