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
public final class RuntimeProbe extends JavaPlugin {
    private final Properties report = new Properties();
    private String nonce;
    private Plugin host;
    @Override public void onEnable() {
        nonce = System.getProperty("vephilim.probe.nonce", "");
        if (!nonce.matches("[a-f0-9]{32}")) {
            getLogger().severe("Missing isolated harness nonce; probe disabled.");
            getServer().getPluginManager().disablePlugin(this); return;
        }
        report.setProperty("nonce",nonce);
        Bukkit.getScheduler().runTaskLater(this,this::inspect,100L);
    }
    private void require(boolean ok,String name) {
        report.setProperty("check."+name,ok?"PASS":"FAIL");
        if(!ok) throw new IllegalStateException(name);
    }
    private Map<?,?> call(String operation,Map<String,String> data) throws Exception {
        var request=new HashMap<String,String>();
        request.put("protocol","1"); request.put("action",operation);
        request.put("capability","vephilim.economy"); request.put("major","1");
        data.forEach((k,v)->request.put("data."+k,v));
        return (Map<?,?>)host.getClass().getMethod("aruApiBridgeV1",Map.class).invoke(host,Map.copyOf(request));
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
            require(Bukkit.getPluginManager().getPlugin("VephilimProfessions")==null,"merchant_absent");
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
