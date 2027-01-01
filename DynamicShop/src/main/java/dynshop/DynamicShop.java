package dynshop;

import com.nisovin.shopkeepers.api.ShopkeepersAPI;
import com.nisovin.shopkeepers.api.events.ShopkeeperTradeCompletedEvent;
import com.nisovin.shopkeepers.api.events.ShopkeeperTradeEvent;
import com.nisovin.shopkeepers.api.shopkeeper.Shopkeeper;
import com.nisovin.shopkeepers.api.shopkeeper.TradingRecipe;
import com.nisovin.shopkeepers.api.shopkeeper.admin.regular.RegularAdminShopkeeper;
import com.nisovin.shopkeepers.api.shopkeeper.offers.TradeOffer;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.RayTraceResult;

public class DynamicShop extends JavaPlugin implements Listener {

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
    }

    private String key(Shopkeeper shop) {
        return "v2." + shop.getUniqueId();
    }

    private boolean isDynamic(Shopkeeper shop) {
        return shop instanceof RegularAdminShopkeeper
            && getConfig().isConfigurationSection(key(shop));
    }

    private List<ConfigurationSection> groups(Shopkeeper shop) {
        ConfigurationSection root = getConfig().getConfigurationSection(key(shop));
        List<ConfigurationSection> list = new ArrayList<>();
        for (String k : root.getKeys(false)) list.add(root.getConfigurationSection(k));
        return list;
    }

    /** 모든 가격의 기준 화폐 */
    private static final Material MONEY = Material.GOLD_NUGGET;

    /*
     * level = 돈 수량 - 물건 수량, unit = 처음 비율에서 작은 쪽 수량
     * 예) 18:1 -> 17:1 -> ... -> 1:1 -> 1:2,  8:8 -> 9:8 또는 8:9
     * 항상 한쪽만 변하고, 두 수량이 같아진 뒤에야 반대쪽이 늘어납니다.
     */
    private static int unit(ConfigurationSection g) {
        return Math.min(g.getInt("m"), g.getInt("g"));
    }

    private static int moneyCount(ConfigurationSection g, int level) {
        return unit(g) + Math.max(0, level);
    }

    private static int goodsCount(ConfigurationSection g, int level) {
        return unit(g) + Math.max(0, -level);
    }

    /** 한 단계를 넘는 데 필요한 거래 수 = 큰 쪽 수량 */
    private static int width(ConfigurationSection g, int level) {
        return unit(g) + Math.abs(level);
    }

    /** 한 칸 한도 (돈, 물건 각각) */
    private int highest(ConfigurationSection g) {
        int max = g.getItemStack("money").getMaxStackSize();
        return Math.max(g.getInt("m") - g.getInt("g"), max - unit(g));
    }

    private int lowest(ConfigurationSection g) {
        int max = g.getItemStack("goods").getMaxStackSize();
        return Math.min(g.getInt("m") - g.getInt("g"), unit(g) - max);
    }

    private int level(ConfigurationSection g, int n) {
        int level = g.getInt("m") - g.getInt("g");
        if (n >= 0) {
            while (level < highest(g) && n >= width(g, level)) {
                n -= width(g, level);
                level++;
            }
        } else {
            int sold = -n - 1;
            while (level > lowest(g) && sold >= width(g, level)) {
                sold -= width(g, level);
                level--;
            }
        }
        return level;
    }

    /** 양 끝에 닿으면 거래 횟수를 더 쌓지 않음 */
    private int clamp(ConfigurationSection g, int n) {
        int start = g.getInt("m") - g.getInt("g");
        int max = 0;
        for (int l = start; l < highest(g); l++) max += width(g, l);
        int min = 1;
        for (int l = start; l > lowest(g); l--) min += width(g, l);
        return Math.max(-min, Math.min(max, n));
    }

    private ItemStack money(ConfigurationSection g, int level) {
        return withAmount(g.getItemStack("money"), moneyCount(g, level));
    }

    private ItemStack goods(ConfigurationSection g, int level) {
        return withAmount(g.getItemStack("goods"), goodsCount(g, level));
    }

    private int buyLevel(ConfigurationSection g) {
        return level(g, g.getInt("count"));
    }

    /** 마지막 거래를 그대로 되돌리는 비율 (무한 복사 방지) */
    private int sellLevel(ConfigurationSection g) {
        return level(g, g.getInt("count") - 1);
    }

    private static ItemStack withAmount(ItemStack item, int amount) {
        ItemStack copy = item.clone();
        copy.setAmount(amount);
        return copy;
    }

    private static boolean same(ItemStack a, ItemStack b) {
        return a.isSimilar(b) && a.getAmount() == b.getAmount();
    }

    private static boolean isExchange(Material m) {
        return m == Material.GOLD_INGOT || m == Material.GOLD_BLOCK;
    }

    /** 편집창의 거래를 읽어 저장. 금 조각 거래만 변동, 나머지(환전 등)는 고정 */
    private void register(RegularAdminShopkeeper shop) {
        List<TradeOffer> offers = new ArrayList<>(shop.getOffers());
        boolean[] used = new boolean[offers.size()];
        ConfigurationSection root = getConfig().createSection(key(shop));
        for (int i = 0; i < offers.size(); i++) {
            if (used[i]) continue;
            TradeOffer a = offers.get(i);
            ItemStack cost = a.getItem1().copy();
            ItemStack result = a.getResultItem().copy();
            ItemStack extra = a.hasItem2() ? a.getItem2().copy() : null;
            boolean buy = cost.getType() == MONEY;
            boolean sell = result.getType() == MONEY;
            ItemStack goods = buy ? result : cost;

            ConfigurationSection g = root.createSection("t" + i);
            if (extra != null || buy == sell || isExchange(goods.getType())) {
                g.set("fixed", true);
                g.set("cost", cost);
                g.set("result", result);
                g.set("extra", extra);
                continue;
            }
            ItemStack money = buy ? cost : result;
            g.set("money", money);
            g.set("goods", goods);
            g.set("m", money.getAmount());
            g.set("g", goods.getAmount());
            g.set("buy", buy);
            g.set("sell", sell);
            g.set("count", 0);

            // 정확히 반대인 거래는 하나의 가격을 함께 사용
            for (int j = i + 1; j < offers.size(); j++) {
                TradeOffer b = offers.get(j);
                if (!used[j] && !b.hasItem2()
                        && same(b.getItem1().copy(), result)
                        && same(b.getResultItem().copy(), cost)) {
                    used[j] = true;
                    g.set("buy", true);
                    g.set("sell", true);
                    break;
                }
            }
        }
        saveConfig();
    }

    private void applyOffers(RegularAdminShopkeeper shop) {
        List<TradeOffer> offers = new ArrayList<>();
        for (ConfigurationSection g : groups(shop)) {
            if (g.getBoolean("fixed")) {
                offers.add(TradeOffer.create(g.getItemStack("result"),
                    g.getItemStack("cost"), g.getItemStack("extra")));
                continue;
            }
            int buy = buyLevel(g);
            int sell = sellLevel(g);
            if (g.getBoolean("buy")) {
                offers.add(TradeOffer.create(goods(g, buy), money(g, buy), null));
            }
            if (g.getBoolean("sell")) {
                offers.add(TradeOffer.create(money(g, sell), goods(g, sell), null));
            }
        }
        shop.setOffers(offers);
        shop.save();
    }

    /** 이 거래가 현재 가격과 맞으면 {그룹, +1 또는 -1} */
    private record Match(ConfigurationSection group, int step) {}

    private Match match(Shopkeeper shop, TradingRecipe r) {
        ItemStack cost = r.getItem1().copy();
        ItemStack result = r.getResultItem().copy();
        for (ConfigurationSection g : groups(shop)) {
            if (g.getBoolean("fixed")) {
                if (same(cost, g.getItemStack("cost")) && same(result, g.getItemStack("result"))) {
                    return new Match(g, 0);
                }
                continue;
            }
            int buy = buyLevel(g);
            int sell = sellLevel(g);
            if (g.getBoolean("buy") && same(result, goods(g, buy))
                    && same(cost, money(g, buy))) {
                return new Match(g, 1);
            }
            if (g.getBoolean("sell") && same(cost, goods(g, sell))
                    && same(result, money(g, sell))) {
                return new Match(g, -1);
            }
        }
        return null;
    }

    // 화면에 남아 있던 옛날 가격으로 거래하는 것을 막음 (Shift 클릭 포함)
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTrade(ShopkeeperTradeEvent event) {
        Shopkeeper shop = event.getShopkeeper();
        if (!isDynamic(shop)) return;

        if (match(shop, event.getTradingRecipe()) == null) {
            event.setCancelled(true);
            event.getPlayer().sendMessage("§e가격이 바뀌었어요. 다시 거래해 주세요. (안 바뀌면 창을 다시 열기)");
            getServer().getScheduler().runTask(this, () -> applyOffers((RegularAdminShopkeeper) shop));
        }
    }

    // 거래가 실제로 성사된 뒤에만 횟수를 반영
    @EventHandler
    public void onCompleted(ShopkeeperTradeCompletedEvent event) {
        ShopkeeperTradeEvent trade = event.getCompletedTrade();
        Shopkeeper shop = trade.getShopkeeper();
        if (!isDynamic(shop)) return;

        Match m = match(shop, trade.getTradingRecipe());
        if (m == null || m.step() == 0) return;
        ConfigurationSection g = m.group();
        int oldBuy = buyLevel(g);
        int oldSell = sellLevel(g);
        g.set("count", clamp(g, g.getInt("count") + m.step()));
        saveConfig();

        if (oldBuy != buyLevel(g) || oldSell != sellLevel(g)) {
            applyOffers((RegularAdminShopkeeper) shop);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player) || args.length != 1) return false;

        RayTraceResult hit = player.getWorld().rayTraceEntities(
            player.getEyeLocation(), player.getEyeLocation().getDirection(), 6,
            e -> !e.equals(player));
        Entity target = hit == null ? null : hit.getHitEntity();
        Shopkeeper found = target == null ? null
            : ShopkeepersAPI.getShopkeeperRegistry().getShopkeeperByEntity(target);
        if (!(found instanceof RegularAdminShopkeeper shop)) {
            player.sendMessage("§c관리자 상점 주민을 바라보고 입력해 주세요.");
            return true;
        }

        String action = args[0].toLowerCase();
        if (action.equals("set")) {
            if (isDynamic(shop)) {
                player.sendMessage("§c이미 설정됐어요. 거래를 바꾸려면 /dynshop off 부터 하세요.");
            } else if (shop.getOffers().isEmpty()) {
                player.sendMessage("§c편집창에서 거래를 먼저 등록하세요.");
            } else {
                register(shop);
                applyOffers(shop);
                player.sendMessage("§a등록된 거래에 가격 변동을 적용했어요.");
            }
            return true;
        }
        if (!isDynamic(shop)) {
            player.sendMessage("§c변동 가격 상점이 아니에요.");
            return true;
        }
        switch (action) {
            case "reset", "off" -> {
                for (ConfigurationSection g : groups(shop)) {
                    if (!g.getBoolean("fixed")) g.set("count", 0);
                }
                applyOffers(shop); // 시작 가격으로 복구
                if (action.equals("off")) getConfig().set(key(shop), null);
                saveConfig();
                player.sendMessage(action.equals("off") ? "§a가격 변동을 껐어요." : "§a가격을 초기화했어요.");
            }
            case "info" -> {
                for (ConfigurationSection g : groups(shop)) {
                    if (g.getBoolean("fixed")) continue;
                    player.sendMessage("§b" + g.getItemStack("goods").getType()
                        + " / " + g.getItemStack("money").getType()
                        + " 구매(조각:물건) " + moneyCount(g, buyLevel(g)) + ":" + goodsCount(g, buyLevel(g)) + ", 누적 " + g.getInt("count"));
                }
            }
            default -> {
                return false;
            }
        }
        return true;
    }
}
