package id.vephilim.probe;

import java.io.OutputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Isolated staging only. No balance, stock, permission or player mutation. */
public final class IntegratedProbe extends JavaPlugin {
    private final Properties report = new Properties();
    private String nonce;
    private Plugin host, professions;
    private String phase;
    @Override public void onEnable() {
        nonce = System.getProperty("vephilim.probe.nonce", "");
        if (!nonce.matches("[a-f0-9]{32}")) {
            getLogger().severe("Missing isolated harness nonce; probe disabled.");
            getServer().getPluginManager().disablePlugin(this); return;
        }
        report.setProperty("nonce",nonce);
        phase=System.getProperty("vephilim.probe.phase","");
        if(!Set.of("default","legacy","native","restart").contains(phase)) {
            getServer().getPluginManager().disablePlugin(this);return;
        }
        report.setProperty("phase",phase);
        Bukkit.getScheduler().runTaskLater(this,this::inspect,220L);
    }
    private void require(boolean ok,String name) {
        report.setProperty("check."+name,ok?"PASS":"FAIL");
        if(!ok) throw new IllegalStateException(name);
    }
    private Map<?,?> call(String operation,Map<String,String> data) throws Exception {
        return callHost(host,"vephilim.economy",operation,data);
    }
    private Map<?,?> callHost(Plugin target,String capability,String operation,Map<String,String> data) throws Exception {
        var request=new HashMap<String,String>();
        request.put("protocol","1"); request.put("action",operation);
        request.put("capability",capability); request.put("major","1");
        data.forEach((k,v)->request.put("data."+k,v));
        return (Map<?,?>)target.getClass().getMethod("aruApiBridgeV1",Map.class).invoke(target,Map.copyOf(request));
    }
    private void inspect() {
        try {
            require(Bukkit.isPrimaryThread(),"main_thread");
            require(Runtime.version().feature()==21,"java21");
            require(Bukkit.getBukkitVersion().startsWith("1.21.11-"),"paper_api");
            report.setProperty("server",Bukkit.getVersion());
            host=Bukkit.getPluginManager().getPlugin("VephilimEconomy");
            require(host!=null && host.isEnabled(),"candidate_enabled");
            require("1.2.0-RC5".equals(host.getPluginMeta().getVersion()),"candidate_version");
            require(Bukkit.getPluginManager().getPlugin("CdrVephilimEconomy")==null,"legacy_absent");
            professions=Bukkit.getPluginManager().getPlugin("VephilimProfessions");
            require(professions!=null && professions.isEnabled(),"professions_enabled");
            require("0.1.0-RC3.3.1".equals(professions.getPluginMeta().getVersion()),"professions_version");
            require(Bukkit.getOnlinePlayers().isEmpty(),"no_players");
            for(String dependency:List.of("Vault","Citizens")) {
                Plugin p=Bukkit.getPluginManager().getPlugin(dependency);
                require(p!=null && p.isEnabled(),dependency);
                report.setProperty("version."+dependency,p.getPluginMeta().getVersion());
            }
            var status=call("call",Map.of("operation","status"));
            require("OK".equals(status.get("status")) && "READY".equals(status.get("data.state"))
                    && "vephilim.economy.committed".equals(status.get("data.topic"))
                    && "1".equals(status.get("data.major")),"bridge_ready");
            require("0".equals(status.get("data.queue")) && "0".equals(status.get("data.accepted")),"no_trades");
            var unknown=call("call",Map.of("operation","receipt","transaction",UUID.randomUUID().toString()));
            require("OK".equals(unknown.get("status")) && "NOT_FOUND".equals(unknown.get("data.state")),"unknown_receipt");
            var mutation=call("call",Map.of("operation","withdraw"));
            require("OK".equals(mutation.get("status")) && "INVALID_REQUEST".equals(mutation.get("data.state")),"mutation_rejected");
            inspectIntegration();
            Object doctor=host.getClass().getMethod("runDoctor").invoke(host);
            int fails=(Integer)doctor.getClass().getMethod("failCount").invoke(doctor);
            int warns=(Integer)doctor.getClass().getMethod("warnCount").invoke(doctor);
            report.setProperty("doctor.fail",Integer.toString(fails));
            report.setProperty("doctor.warn",Integer.toString(warns));
            require(fails==0,"doctor");
            String safety=(String)host.getClass().getMethod("safetyStatusSummary").invoke(host);
            require(safety.equals("safety=OK, persistentLock=false, pendingTx=0"),"safety");
            var stock=new YamlConfiguration();
            stock.load(host.getDataFolder().toPath().resolve("stock.yml").toFile());
            require(stock.getInt("meta.schema",-1)==1,"stock_schema");
            var leaves=new TreeMap<String,String>();
            for(var entry:stock.getValues(true).entrySet()) {
                if(entry.getKey().startsWith("shops.") && !(entry.getValue() instanceof ConfigurationSection))
                    leaves.put(entry.getKey(),String.valueOf(entry.getValue()));
            }
            var digest=MessageDigest.getInstance("SHA-256");
            for(var entry:leaves.entrySet()) {
                digest.update(entry.getKey().getBytes(StandardCharsets.UTF_8)); digest.update((byte)0);
                digest.update(entry.getValue().getBytes(StandardCharsets.UTF_8)); digest.update((byte)0);
            }
            report.setProperty("stock.entries",Integer.toString(leaves.size()));
            report.setProperty("stock.semantic.sha256",HexFormat.of().formatHex(digest.digest()));
            Bukkit.getScheduler().runTaskAsynchronously(this,()->{
                boolean rejected=false;
                try { rejected="WRONG_THREAD".equals(call("call",Map.of("operation","status")).get("status")); }
                catch(Exception | LinkageError failure) { getLogger().warning(failure.toString()); }
                final boolean ok=rejected;
                Bukkit.getScheduler().runTask(this,()->{
                    try { require(ok,"off_thread_rejected"); finish("PASS"); }
                    catch(Exception | LinkageError failure) { fail(failure); }
                });
            });
        } catch(Exception | LinkageError failure) { fail(failure); }
    }
    private String status(String field) throws Exception {
        var f=professions.getClass().getDeclaredField(field);f.setAccessible(true);
        Object value=f.get(professions);
        var m=value.getClass().getDeclaredMethod("status");m.setAccessible(true);return (String)m.invoke(value);
    }
    private Map<String,String> event(UUID id,String publisher,Map<String,String> payload) {
        var wire=new HashMap<String,String>();
        wire.put("id",id.toString());wire.put("publisher",publisher);
        wire.put("topic","vephilim.economy.committed");wire.put("major","1");
        payload.forEach((k,v)->wire.put("p."+k,v));return wire;
    }
    private boolean delivery(Map<?,?> response,String state,String delivered) {
        return "OK".equals(response.get("status")) && state.equals(response.get("data.state"))
            && delivered.equals(response.get("data.delivered")) && "0".equals(response.get("data.failed"));
    }
    private Map<?,?> send(Map<String,String> wire) throws Exception {
        return callHost(professions,"aruapi.events","call",wire);
    }
    private void inspectIntegration() throws Exception {
        var query=callHost(professions,"vephilim.professions","call",Map.of("operation","profile","uuid",UUID.randomUUID().toString()));
        require("OK".equals(query.get("status")) && "UNAVAILABLE".equals(query.get("data.state")),"profile_readonly");
        var mutation=callHost(professions,"vephilim.professions","call",Map.of("operation","pay"));
        require("OK".equals(mutation.get("status")) && "INVALID_OPERATION".equals(mutation.get("data.state")),"profile_mutation_denied");
        var vault=Bukkit.getPluginManager().getPlugin("Vault");
        Class<?> api=Class.forName("net.milkbowl.vault.economy.Economy",false,vault.getClass().getClassLoader());
        var registration=Bukkit.getServicesManager().getRegistration(api);
        require(registration!=null && registration.getPlugin().isEnabled()
            && Boolean.TRUE.equals(api.getMethod("isEnabled").invoke(registration.getProvider())),"vault_provider");
        String provider=(String)api.getMethod("getName").invoke(registration.getProvider());
        require(provider!=null&&!provider.isBlank(),"provider_name");
        report.setProperty("provider.plugin",registration.getPlugin().getName());report.setProperty("provider.name",provider);
        // Vault may own the service registration even when Essentials supplies the implementation.
        require(Bukkit.getPluginManager().isPluginEnabled("Essentials"),"essentials_enabled");
        var cfg=new YamlConfiguration();cfg.load(professions.getDataFolder().toPath().resolve("config.yml").toFile());
        require(!cfg.getBoolean("economy.enabled",true) && status("payouts").startsWith("payouts=OFF"),"global_payouts_off");
        boolean nativeMode=phase.equals("native")||phase.equals("restart");
        String expected=phase.equals("default")?"OFF":phase.equals("legacy")?"INVALID_CONFIG":"READY";
        String actual=status("merchant");
        report.setProperty("merchant.initial.actual",actual);
        report.setProperty("merchant.initial.expected",expected);
        report.setProperty("merchant.config.adapter",cfg.getString("economy.merchant-adapter","<missing>"));
        report.setProperty("merchant.config.automatic",Boolean.toString(cfg.getBoolean("economy.automatic-trading")));
        report.setProperty("merchant.config.sharedVault",Boolean.toString(cfg.getBoolean("economy.merchant-confirm-shared-vault")));
        report.setProperty("merchant.config.shops",Integer.toString(cfg.getStringList("economy.merchant-shops").size()));
        report.setProperty("merchant.config.minimum",Integer.toString(cfg.getInt("economy.minimum-purchase")));
        if(!actual.equals("trading="+expected+" | observed=0 | rejected=0 | queued=0")) {
            getLogger().warning("Merchant initial mismatch: expected="+expected+" actual="+actual
                +" adapter="+report.getProperty("merchant.config.adapter")
                +" automatic="+report.getProperty("merchant.config.automatic")
                +" sharedVault="+report.getProperty("merchant.config.sharedVault")
                +" shops="+report.getProperty("merchant.config.shops")
                +" minimum="+report.getProperty("merchant.config.minimum"));
            try {
                Class<?> bridge=Class.forName("id.vephilim.professions.libs.aruapi.BridgeV1",false,professions.getClass().getClassLoader());
                var result=(Map<?,?>)bridge.getMethod("request",Object.class,String.class,String.class,int.class,Map.class)
                    .invoke(null,host,"call","vephilim.economy",1,Map.of("operation","status"));
                report.setProperty("merchant.consumer.bridge.status",String.valueOf(result.get("status")));
                report.setProperty("merchant.consumer.bridge.state",String.valueOf(result.get("data.state")));
                report.setProperty("merchant.consumer.bridge.topic",String.valueOf(result.get("data.topic")));
                report.setProperty("merchant.consumer.bridge.major",String.valueOf(result.get("data.major")));
                getLogger().warning("Consumer Bridge diagnostic (after startup): "+result);
            } catch(Exception | LinkageError failure) {
                report.setProperty("merchant.consumer.bridge.error",failure.getClass().getName());
                getLogger().warning("Consumer Bridge diagnostic failed: "+failure);
            }
        }
        require(actual.equals("trading="+expected+" | observed=0 | rejected=0 | queued=0"),"merchant_initial_state");
        UUID tx=UUID.randomUUID(),id=UUID.randomUUID();
        var payload=Map.ofEntries(Map.entry("transaction",tx.toString()),Map.entry("player",UUID.randomUUID().toString()),
            Map.entry("world",Bukkit.getWorlds().getFirst().getUID().toString()),Map.entry("shop","food"),
            Map.entry("listing","bread"),Map.entry("material","BREAD"),Map.entry("type","BUY"),
            Map.entry("amount","1"),Map.entry("unit-price","100.0"),Map.entry("total","100.0"),
            Map.entry("stock-before","20"),Map.entry("stock-after","19"),Map.entry("committed-at",java.time.Instant.now().toString()),
            Map.entry("provider-plugin",registration.getPlugin().getName()),Map.entry("provider-name",provider));
        var unknown=call("call",Map.of("operation","receipt","transaction",tx.toString()));
        require("OK".equals(unknown.get("status")) && "NOT_FOUND".equals(unknown.get("data.state")),"synthetic_absent_producer");
        var wire=event(id,"VephilimEconomy",payload);
        String delivered=nativeMode?"DELIVERED":"NO_SUBSCRIBERS", count=nativeMode?"1":"0";
        require(delivery(send(wire),delivered,count),"event_subscription_gate");
        require(delivery(send(wire),nativeMode?"DUPLICATE":"NO_SUBSCRIBERS","0"),"event_id_duplicate");
        require(delivery(send(event(UUID.randomUUID(),"VephilimEconomy",payload)),delivered,count),"same_tx_new_event");
        require(delivery(send(event(UUID.randomUUID(),"FixtureOtherPlugin",payload)),delivered,count),"wrong_publisher_event");
        var malformed=new HashMap<>(payload);malformed.put("total","NaN");
        require(delivery(send(event(UUID.randomUUID(),"VephilimEconomy",malformed)),delivered,count),"malformed_receipt_event");
        String n=nativeMode?"4":"0";
        require(status("merchant").equals("trading="+expected+" | observed="+n+" | rejected="+n+" | queued=0"),"all_events_denied");
        require(status("payouts").startsWith("payouts=OFF") && status("payouts").endsWith("pending=0"),"no_pending_payouts");
        var after=call("call",Map.of("operation","status"));
        require("0".equals(after.get("data.accepted")) && "0".equals(after.get("data.queue")),"producer_unchanged");
        report.setProperty("merchant.status",status("merchant"));
        report.setProperty("payouts.status",status("payouts"));
    }
    private void fail(Throwable failure) {
        getLogger().log(java.util.logging.Level.SEVERE,"Runtime smoke failed",failure);
        report.setProperty("failure",failure.toString());
        try { finish("FAIL"); } catch(Exception e) { getLogger().severe(e.toString()); }
    }
    private void finish(String status) throws Exception {
        report.setProperty("status",status);
        Path target=Path.of("vephilim-probe-"+nonce+".properties").toAbsolutePath();
        Path temp=target.resolveSibling(target.getFileName()+".tmp");
        try(OutputStream out=Files.newOutputStream(temp,StandardOpenOption.CREATE_NEW)) { report.store(out,"Isolated runtime smoke, not production approval"); }
        Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE);
        getLogger().info("VEPHILIM_RUNTIME_SMOKE_"+status+" nonce="+nonce);
    }
}
