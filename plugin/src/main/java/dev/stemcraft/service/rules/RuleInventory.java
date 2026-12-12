package dev.stemcraft.service.rules;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ToDoubleFunction;

/** Bounded inventory operations. A failed transfer never changes either inventory. */
final class RuleInventory {
    static final String GIVE = "give-player-items";
    static final String EXCHANGE = "exchange-player-items";
    static final String TAKE = "take-open-container-items";
    static final String DROP = "add-pending-drop";
    static final Set<String> ACTIONS = Set.of(GIVE,EXCHANGE,TAKE,DROP);

    private RuleInventory() { }

    static List<Map<String,Object>> catalogue(List<String> contexts) {
        return List.of(
            spec(GIVE,"Give items (save success in)",contexts,
                List.of(field("material","item","text","torch"),field("amount","amount","number-value",1))),
            spec(EXCHANGE,"Trade items (save success in)",contexts,
                List.of(field("cost","take one","text","emerald"),field("material","give one","text","cookie"))),
            spec(TAKE,"Take from opened container (save success in)",contexts,
                List.of(field("material","item","text","cookie"),field("amount","amount","number-value",1))),
            Map.of("id",DROP,"label","Add to pending drops","category","drops","contexts",contexts,"children","",
                "fields",List.of(field("material","item","text","cookie"),field("amount","amount","number-value",1))));
    }

    private static Map<String,Object> field(String id,String label,String kind,Object initial) {
        return Map.of("id",id,"label",label,"kind",kind,"initial",initial,"min",1,"max",64);
    }

    private static Map<String,Object> spec(String id,String label,List<String> contexts,List<Map<String,Object>> fields) {
        var all = new java.util.ArrayList<>(fields);
        all.add(field("result","success","variable-name","success"));
        return Map.of("id",id,"label",label,"category","inventory","contexts",contexts,"children","","fields",List.copyOf(all));
    }

    static Map<String,Object> validate(String id,Map<?,?> row) {
        var result = new java.util.LinkedHashMap<String,Object>();
        result.put("material",material(row.get("material")).getKey().toString());
        if (!DROP.equals(id)) result.put("result",RuleVariables.name(row.get("result")));
        if (EXCHANGE.equals(id)) result.put("cost",material(row.get("cost")).getKey().toString());
        else result.put("amount",RuleExpressions.numberOperand(row.get("amount"),(op,reporter,ignored) -> {
            if (!Set.of("damage","applied-damage","entry-count","player-health","player-max-health",
                    "player-air","player-max-air","player-food","player-max-food","world-time").contains(reporter))
                throw new IllegalArgumentException("Connect a number or an amount block.");
            return reporter;
        }));
        return Map.copyOf(result);
    }

    static Material material(Object input) {
        Material material = input instanceof String text ? Material.matchMaterial(text.strip()) : null;
        if (material == null || material.isAir() || !material.isItem() || material.isLegacy())
            throw new IllegalArgumentException("Use an item ID like minecraft:cookie.");
        return material;
    }

    static boolean run(String id,Map<String,Object> args,Player player,Object openedBlock,ToDoubleFunction<Object> number) {
        if (player == null || !player.isOnline() || !player.isValid()
            || (player.getGameMode() != org.bukkit.GameMode.SURVIVAL && player.getGameMode() != org.bukkit.GameMode.ADVENTURE))
            return false;
        double amount = EXCHANGE.equals(id) ? 1 : number.applyAsDouble(args.get("amount"));
        if (!Double.isFinite(amount) || amount != Math.rint(amount) || amount < 1 || amount > 64) return false;
        var reward = new ItemStack(material(args.get("material")));
        var inventory = player.getInventory();
        var after = copy(inventory);
        if (EXCHANGE.equals(id) && !remove(after,new ItemStack(material(args.get("cost"))),1)) return false;
        if (!add(after,reward,(int)amount,inventory.getMaxStackSize())) return false;
        if (TAKE.equals(id)) {
            if (!(openedBlock instanceof Block block) || !block.getWorld().equals(player.getWorld())
                || block.getLocation().add(.5,.5,.5).distanceSquared(player.getLocation()) > 64
                || !(block.getState() instanceof Container container)) return false;
            Inventory source = container.getInventory();
            ItemStack[] remaining = copy(source);
            if (!remove(remaining,reward,(int)amount)) return false;
            ItemStack[] previous = copy(source);
            source.setStorageContents(remaining);
            try { inventory.setStorageContents(after); }
            catch (RuntimeException failure) {
                source.setStorageContents(previous);
                throw failure;
            }
        } else inventory.setStorageContents(after);
        return true;
    }

    private static ItemStack[] copy(Inventory inventory) {
        return Arrays.stream(inventory.getStorageContents()).map(stack -> stack == null ? null : stack.clone())
            .toArray(ItemStack[]::new);
    }

    static boolean remove(ItemStack[] slots,ItemStack item,int amount) {
        for (int i=0;i<slots.length && amount>0;i++) {
            ItemStack stack = slots[i];
            if (stack == null || !stack.isSimilar(item)) continue;
            int taken = Math.min(amount,stack.getAmount());
            amount -= taken;
            if (taken == stack.getAmount()) slots[i] = null;
            else stack.setAmount(stack.getAmount()-taken);
        }
        return amount == 0;
    }

    static boolean add(ItemStack[] slots,ItemStack item,int amount,int inventoryLimit) {
        int limit = Math.min(inventoryLimit,item.getMaxStackSize());
        if (limit < 1) return false;
        for (ItemStack stack : slots) {
            if (amount == 0) return true;
            if (stack == null || !stack.isSimilar(item)) continue;
            int added = Math.min(amount,Math.max(0,limit-stack.getAmount()));
            stack.setAmount(stack.getAmount()+added);
            amount -= added;
        }
        for (int i=0;i<slots.length && amount>0;i++) {
            if (slots[i] != null && !slots[i].getType().isAir()) continue;
            var stack = item.clone();
            stack.setAmount(Math.min(limit,amount));
            amount -= stack.getAmount();
            slots[i] = stack;
        }
        return amount == 0;
    }
}
