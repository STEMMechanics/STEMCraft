package dev.stemcraft.service.rules;

import org.bukkit.entity.Player;

import java.util.List;
import java.util.Map;

/** Add points for the event player (the shooter on impact), in a named workshop round. */
public final class RuleRoundScore {
    public static final String ACTION = "add-round-points";
    static final int MAX_POINTS = 100;
    private static final List<String> EVENTS = List.of("item-use","item-projectile-impact");

    private RuleRoundScore() {}

    static Map<String,Object> descriptor() {
        return Map.of("id",ACTION,"label","add","category","action","contexts",EVENTS,"fields",List.of(
            Map.of("id","amount","label","","kind","number-value","min",1,"max",MAX_POINTS,"initial",1),
            Map.of("id","round","label","points to my score in round","kind","text","initial","gallery:round")));
    }

    public static void requireEvent(String event) {
        if (!EVENTS.contains(event))
            throw new IllegalArgumentException("Add round points belongs under item use or projectile impact.");
    }

    public static Map<String,Object> arguments(Map<?,?> raw) {
        String round;
        try {
            round = RulePlayerData.key(raw.get("round"));
        } catch (IllegalArgumentException error) {
            throw new IllegalArgumentException("Use a round ID like gallery:round.");
        }
        var amount = RuleExpressions.basicNumber(raw.get("amount"));
        if (amount instanceof Number fixed
            && (fixed.doubleValue() < 1 || fixed.doubleValue() > MAX_POINTS || fixed.doubleValue() != Math.rint(fixed.doubleValue())))
            throw new IllegalArgumentException("Add a whole number of points from 1 to 100.");
        return Map.of("round",round,"amount",amount);
    }

    public static void award(Player player,String round,double amount) {
        ScriptGameActions.addRoundScore(player,round,amount);
    }
}
