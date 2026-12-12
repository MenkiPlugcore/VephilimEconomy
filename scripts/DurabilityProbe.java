import java.lang.reflect.*;
import java.math.BigDecimal;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

/** Calls the exact relocated production classes, on synthetic data only. */
public class DurabilityProbe {
    private static final UUID TX=UUID.fromString("bb126361-6038-43bb-87b9-23a727ed9b39");
    private static final UUID ACCOUNT=UUID.fromString("5f0f04a1-a641-48bb-888e-6aa565d045d9");
    private static final UUID PENDING=UUID.fromString("6b401ab6-4ac6-4e7a-b99d-23c23a668530");
    private static final long HOUR=500000L;
    private static String stage="initialization";
    private static void require(boolean ok,String check) {
        if(!ok) throw new IllegalStateException(check);
        System.out.println("CHECK_PASS "+check);
    }
    private static Object call(Object obj,String name,Class<?>[] types,Object... args) throws Exception {
        var m=obj.getClass().getDeclaredMethod(name,types);m.setAccessible(true);return m.invoke(obj,args);
    }
    private static Object construct(Class<?> c,Class<?>[] types,Object... args) throws Exception {
        var ctor=c.getDeclaredConstructor(types);ctor.setAccessible(true);return ctor.newInstance(args);
    }
    private static Object constant(Class<?> c,String name) {
        for(Object value:c.getEnumConstants()) if(value.toString().equals(name)) return value;
        throw new IllegalArgumentException(name);
    }
    private static Object tx(Class<?> transaction,Class<?> direction,UUID id,int amount) throws Exception {
        return construct(transaction,new Class<?>[]{UUID.class,UUID.class,direction,BigDecimal.class},
            id,ACCOUNT,constant(direction,"CREDIT"),BigDecimal.valueOf(amount));
    }
    private static Object reserve(Object ledger,Class<?> transaction,Object tx) throws Exception {
        return call(ledger,"reserve",new Class<?>[]{transaction},tx);
    }
    private static Object ticket(Object reservation) throws Exception {
        return ((Optional<?>)call(reservation,"ticket",new Class<?>[]{})).orElseThrow();
    }
    private static String status(Object reservation) throws Exception {
        return call(reservation,"status",new Class<?>[]{}).toString();
    }
    private static boolean budget(Object b,int amount) throws Exception {
        return (Boolean)call(b,"reserve",new Class<?>[]{UUID.class,long.class,int.class,int.class},ACCOUNT,HOUR,amount,20);
    }
    private static void audit(Class<?> c,Path root) throws Exception {
        var m=c.getDeclaredMethod("check",Path.class);m.setAccessible(true);m.invoke(null,root);
    }
    private static void run(Path jar,Path root,String phase) throws Exception {
        require(Runtime.version().feature()==21,"java21");
        try(var loader=new URLClassLoader(new java.net.URL[]{jar.toUri().toURL()},ClassLoader.getPlatformClassLoader())) {
            String prefix="id.vephilim.professions.libs.aruapi.economy.";
            Class<?> ledgerType=loader.loadClass(prefix+"TransactionLedger");
            Class<?> transaction=loader.loadClass(prefix+"Transaction");
            Class<?> direction=loader.loadClass(prefix+"Transaction$Direction");
            Class<?> outcome=loader.loadClass(prefix+"TransactionLedger$Outcome");
            Class<?> budgetType=loader.loadClass("id.vephilim.professions.HourlyBudget");
            Class<?> auditType=loader.loadClass("id.vephilim.professions.JournalAudit");
            stage="ledger_constructor";
            Path shared=root.resolve("sdk");
            if(phase.equals("write")) Files.createDirectory(shared);
            Path ledgerRoot=shared.resolve("data/transactions/vephilim-professions");
            Object ledger=construct(ledgerType,new Class<?>[]{Path.class,String.class},shared,"vephilim-professions");
            require(true,"ledger_directory_force");
            stage="budget_constructor";
            Object b=construct(budgetType,new Class<?>[]{Path.class},root.resolve("hourly-budget"));
            require(true,"budget_directory_force");
            Object t=tx(transaction,direction,TX,10);
            if(phase.equals("write")) {
                stage="reserve_and_finish";
                Object reservation=reserve(ledger,transaction,t);
                require(status(reservation).equals("NEW"),"new_intent");
                Object ticket=ticket(reservation);
                var count=new int[]{0};
                Function<Object,Object> effect=ignored->{count[0]++;return constant(outcome,"APPLIED");};
                require(call(ticket,"apply",new Class<?>[]{Function.class},effect).toString().equals("APPLIED"),"synthetic_effect");
                try {
                    call(ticket,"apply",new Class<?>[]{Function.class},effect);
                    throw new AssertionError("double effect allowed");
                } catch(InvocationTargetException expected) {
                    require(expected.getCause() instanceof IllegalStateException && count[0]==1,"same_ticket_no_replay");
                }
                call(ticket,"finish",new Class<?>[]{});
                require(Files.readString(ledgerRoot.resolve(TX+".result")).equals("APPLIED\n"),"result_persisted");
                require(status(reserve(ledger,transaction,t)).equals("APPLIED"),"duplicate_no_ticket");
                require(((Optional<?>)call(reserve(ledger,transaction,t),"ticket",new Class<?>[]{})).isEmpty(),"duplicate_ticket_absent");
                require(status(reserve(ledger,transaction,tx(transaction,direction,TX,11))).equals("CONFLICT"),"conflicting_amount_denied");
                stage="budget_reserve";
                require(budget(b,10),"budget_first");
                require(budget(b,10),"budget_second");
                require(!budget(b,1),"budget_cap");
                stage="journal_audit";
                audit(auditType,ledgerRoot);
                require(true,"journal_audit_clean");
            } else if(phase.equals("reopen")) {
                stage="reopen_ledger";
                audit(auditType,ledgerRoot);
                require(true,"journal_reopen_clean");
                Object duplicate=reserve(ledger,transaction,t);
                require(status(duplicate).equals("APPLIED"),"restart_duplicate");
                require(((Optional<?>)call(duplicate,"ticket",new Class<?>[]{})).isEmpty(),"restart_no_ticket");
                require(!budget(b,1),"restart_budget_cap");
                stage="unresolved_intent";
                Object pending=tx(transaction,direction,PENDING,10);
                require(status(reserve(ledger,transaction,pending)).equals("NEW"),"unresolved_fixture_created");
                Object repeated=reserve(ledger,transaction,pending);
                require(status(repeated).equals("UNKNOWN"),"unresolved_no_replay");
                require(((Optional<?>)call(repeated,"ticket",new Class<?>[]{})).isEmpty(),"unresolved_no_ticket");
                try {
                    audit(auditType,ledgerRoot);
                    throw new AssertionError("unresolved audit accepted");
                } catch(InvocationTargetException expected) {
                    require(expected.getCause() instanceof java.io.IOException,"unresolved_audit_denied");
                }
            } else throw new IllegalArgumentException("unknown phase");
        }
    }
    public static void main(String[] args) {
        try {
            if(args.length!=3) throw new IllegalArgumentException("jar, fixture root, phase required");
            run(Path.of(args[0]),Path.of(args[1]),args[2]);
            System.out.println("DURABILITY_PHASE_PASS "+args[2]);
        } catch(Throwable failure) {
            Throwable cause=failure;
            while(cause instanceof InvocationTargetException && cause.getCause()!=null) cause=cause.getCause();
            System.err.println("DURABILITY_PHASE_FAIL stage="+stage+" cause="+cause.getClass().getName()+": "+cause.getMessage());
            System.exit(1);
        }
    }
}
