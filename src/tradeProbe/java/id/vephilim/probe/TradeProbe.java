package id.vephilim.probe;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Console-only observer. Never calls transaction or balance mutation methods. */
public final class TradeProbe extends JavaPlugin {
    private Plugin economy, professions;
    private String nonce, name;
    private UUID account;
    private int phase;
    private boolean failed;
    private final Properties report=new Properties();
    private Path ledger,audit;
    private Object provider;
    private Class<?> api;
    private String providerOwner,providerName;
    private String buyId;
    @Override public void onEnable() {
        nonce=System.getProperty("vephilim.trade.nonce","");
        name=System.getProperty("vephilim.trade.player","");
        if(!nonce.matches("[0-9a-f]{32}") || !name.matches("[A-Za-z0-9_]{3,16}")) {
            getServer().getPluginManager().disablePlugin(this);return;
        }
        account=UUID.nameUUIDFromBytes(("OfflinePlayer:"+name).getBytes(StandardCharsets.UTF_8));
        report.setProperty("nonce",nonce);report.setProperty("account",account.toString());
        report.setProperty("status","INCOMPLETE");
        economy=Bukkit.getPluginManager().getPlugin("VephilimEconomy");
        professions=Bukkit.getPluginManager().getPlugin("VephilimProfessions");
        ledger=Path.of("plugins","AruAPI","data","transactions","vephilim-professions");
        audit=economy.getDataFolder().toPath().resolve("logs/audit.log");
        getLogger().info("Observer armed for "+name+"; use console vqual baseline after setup");
    }
    private void need(boolean ok,String reason) {
        if(!ok) throw new IllegalStateException(reason);
    }
    private Object field(Plugin p,String key) throws Exception {
        var f=p.getClass().getDeclaredField(key);f.setAccessible(true);return f.get(p);
    }
    private String status(String key) throws Exception {
        Object o=field(professions,key);var m=o.getClass().getDeclaredMethod("status");
        m.setAccessible(true);return (String)m.invoke(o);
    }
    private Map<?,?> bridge(Plugin p,String capability,Map<String,String> data) throws Exception {
        Map<String,String> w=new HashMap<>(Map.of("protocol","1","action","call","capability",capability,"major","1"));
        data.forEach((k,v)->w.put("data."+k,v));
        var result=(Map<?,?>)p.getClass().getMethod("aruApiBridgeV1",Map.class).invoke(p,Map.copyOf(w));
        need("OK".equals(result.get("status")),"bridge "+capability+" "+result);return result;
    }
    private int stock() throws Exception {
        Object o=field(economy,"stockRepository");
        return (Integer)o.getClass().getMethod("getStock",String.class,String.class).invoke(o,"qual","bread");
    }
    private void provider() throws Exception {
        var vault=Bukkit.getPluginManager().getPlugin("Vault");
        api=Class.forName("net.milkbowl.vault.economy.Economy",false,vault.getClass().getClassLoader());
        var reg=Bukkit.getServicesManager().getRegistration(api);
        need(reg!=null && reg.getPlugin().isEnabled(),"Vault registration");
        String owner=reg.getPlugin().getName(), impl=(String)api.getMethod("getName").invoke(reg.getProvider());
        need(owner.equals(System.getProperty("vephilim.trade.provider","")),"provider owner "+owner);
        if(provider==null) {provider=reg.getProvider();providerOwner=owner;providerName=impl;}
        need(provider==reg.getProvider() && owner.equals(providerOwner) && impl.equals(providerName),"provider changed");
    }
    private Map<String,String> row(String line) {
        Map<String,String> result=new HashMap<>();
        for(String token:line.split(" \\| ")) {
            int i=token.indexOf('=');if(i>0) result.put(token.substring(0,i),token.substring(i+1));
        }
        return result;
    }
    private void save() throws Exception {
        Path file=Path.of("trade-"+nonce+".properties"),tmp=file.resolveSibling(file.getFileName()+".tmp");
        try(var out=Files.newOutputStream(tmp,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING)) {
            report.store(out,"Isolated staging only");
        }
        Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
    private void check(String label) throws Exception {
        need(Bukkit.isPrimaryThread(),"main thread");
        need(economy.isEnabled() && professions.isEnabled(),"candidate enabled");
        need("1.2.0-RC5".equals(economy.getPluginMeta().getVersion()) && "0.1.0-RC3.3.1".equals(professions.getPluginMeta().getVersion()),"versions");
        need(Bukkit.getBukkitVersion().startsWith("1.21.11-") && Runtime.version().feature()==21,"runtime version");
        Player p=Bukkit.getPlayerExact(name);
        need(p!=null && p.getUniqueId().equals(account) && Bukkit.getOnlinePlayers().size()==1,"fixture player");
        need(!p.isOp() && p.getGameMode()==GameMode.SURVIVAL && p.getWorld().getName().equals("fixture-world"),"non-op survival fixture world");
        provider();
        var profile=bridge(professions,"vephilim.professions",Map.of("operation","profile","uuid",account.toString()));
        need("ASSIGNED".equals(profile.get("data.state")) && "merchant".equals(profile.get("data.profession")),"merchant profile");
        String payout=status("payouts"),merchant=status("merchant");
        need(payout.equals("payouts=READY | vault=true | pending=0"),"payout status "+payout);
        need(!Files.exists(professions.getDataFolder().toPath().resolve("PAYOUT-HALT")),"payout halt");
        need("safety=OK, persistentLock=false, pendingTx=0".equals(economy.getClass().getMethod("safetyStatusSummary").invoke(economy)),"economy safety");
        Object doctor=economy.getClass().getMethod("runDoctor").invoke(economy);
        need((Integer)doctor.getClass().getMethod("failCount").invoke(doctor)==0,"doctor failures");
        double balance=(Double)api.getMethod("getBalance",OfflinePlayer.class).invoke(provider,p);
        int bread=0;for(ItemStack item:p.getInventory().getStorageContents())
            if(item!=null && item.getType()==Material.BREAD) bread+=item.getAmount();
        int count=stock();
        var feed=bridge(economy,"vephilim.economy",Map.of("operation","status"));
        need("READY".equals(feed.get("data.state")) && "0".equals(feed.get("data.queue")),"feed state "+feed);
        need("0".equals(feed.get("data.dropped")) && "0".equals(feed.get("data.delivery-missed")),"receipt losses");
        int expectedAccepted=Math.min(phase,2);
        need(Integer.toString(expectedAccepted).equals(feed.get("data.accepted")),"receipt count "+feed);
        int expectedBalance=new int[]{1000,910,950,950}[phase];
        int expectedBread=new int[]{0,1,0,0}[phase],expectedStock=new int[]{20,19,20,20}[phase];
        need(Double.compare(balance,expectedBalance)==0,"balance "+balance+" expected "+expectedBalance);
        need(bread==expectedBread && count==expectedStock,"inventory/stock "+bread+"/"+count);
        String expectedMerchant=new String[]{"trading=READY | observed=0 | rejected=0 | queued=0",
            "trading=READY | observed=1 | rejected=0 | queued=1","trading=READY | observed=2 | rejected=1 | queued=1",
            "trading=READY | observed=2 | rejected=1 | queued=1"}[phase];
        need(merchant.equals(expectedMerchant),"merchant counters "+merchant);
        List<String> lines=Files.readAllLines(audit);
        need(lines.size()==phase,"audit row count "+lines.size());
        if(phase>0) {
            var row=row(lines.getLast());
            String id=row.get("tx");need(UUID.fromString(id).toString().equals(id),"tx id");
            need(row.get("player").endsWith("("+account+")") && "qual".equals(row.get("shop")) && "bread".equals(row.get("listing")),"audit identity");
            need((phase==1?"BUY":"SELL").equals(row.get("type")),"audit type");
            need((phase==3?"REJECTED":"SUCCESS").equals(row.get("status")),"audit status "+row);
            if(phase<3) {
                need("1".equals(row.get("amount")) && Double.parseDouble(row.get("total"))==(phase==1?100:40),"audit amount/total");
                var receipt=bridge(economy,"vephilim.economy",Map.of("operation","receipt","transaction",id));
                need("COMMITTED".equals(receipt.get("data.state")),"live receipt missing or expired (checkpoint within 30s)");
                need(id.equals(receipt.get("data.transaction")) && account.toString().equals(receipt.get("data.player"))
                    && p.getWorld().getUID().toString().equals(receipt.get("data.world"))
                    && "qual".equals(receipt.get("data.shop")) && "bread".equals(receipt.get("data.listing"))
                    && "BREAD".equals(receipt.get("data.material")) && row.get("type").equals(receipt.get("data.type"))
                    && "1".equals(receipt.get("data.amount")) && Double.parseDouble((String)receipt.get("data.total"))==(phase==1?100:40)
                    && Integer.toString(phase==1?20:19).equals(receipt.get("data.stock-before"))
                    && Integer.toString(expectedStock).equals(receipt.get("data.stock-after"))
                    && providerOwner.equals(receipt.get("data.provider-plugin")) && providerName.equals(receipt.get("data.provider-name")),"receipt content");
                if(phase==1) buyId=id;
            } else {
                var receipt=bridge(economy,"vephilim.economy",Map.of("operation","receipt","transaction",id));
                need("NOT_FOUND".equals(receipt.get("data.state")),"rejected trade receipt");
            }
            report.setProperty(label+".tx",id);
        }
        try(var entries=Files.list(ledger)) {
            var names=entries.map(x->x.getFileName().toString()).collect(java.util.stream.Collectors.toSet());
            need(names.equals(phase==0?Set.of():Set.of(buyId+".intent",buyId+".result")),"unexpected ledger records "+names);
        }
        if(phase>0) {
            need(Files.readString(ledger.resolve(buyId+".intent")).equals(account+"\nCREDIT\n10\n"),"intent fingerprint");
            need(Files.readString(ledger.resolve(buyId+".result")).equals("APPLIED\n"),"actual ledger outcome");
            Path budget=professions.getDataFolder().toPath().resolve("hourly-budget");
            try(var entries=Files.list(budget)) {
                var list=entries.toList();
                need(list.size()==1 && list.getFirst().getFileName().toString().startsWith(account+"-")
                    && Files.readString(list.getFirst()).equals("10\n"),"hourly budget evidence");
            }
        }
        report.setProperty(label+".balance",Double.toString(balance));
        report.setProperty(label+".bread",Integer.toString(bread));
        report.setProperty(label+".stock",Integer.toString(count));
        report.setProperty(label+".merchant",merchant);
        report.setProperty(label+".payout",payout);
        report.setProperty(label+".accepted",Integer.toString(expectedAccepted));
        report.setProperty(label+".status","PASS");
        if(phase==3) report.setProperty("status","PASS");
        save();
        getLogger().info("TRADE_CHECKPOINT_PASS "+label+" balance="+balance+" bread="+bread+" stock="+count);
        phase++;
    }
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args) {
        if(!(sender instanceof ConsoleCommandSender)) return true;
        if(failed || phase>=4) {sender.sendMessage("Qualification terminal; do not retry or trade again.");return true;}
        String expected=new String[]{"baseline","buy","sell","reject"}[phase];
        if(args.length!=1 || !expected.equals(args[0])) {sender.sendMessage("Next checkpoint: vqual "+expected);return true;}
        try {check(expected);}
        catch(Exception | LinkageError e) {
            failed=true;report.setProperty("status","FAIL");report.setProperty("failure",e.toString());
            try {save();} catch(Exception ignored) {}
            getLogger().log(java.util.logging.Level.SEVERE,"TRADE_CHECKPOINT_FAIL "+expected,e);
            sender.sendMessage("STOP. Do not repeat transaction; preserve evidence and stop server.");
        }
        return true;
    }
}
