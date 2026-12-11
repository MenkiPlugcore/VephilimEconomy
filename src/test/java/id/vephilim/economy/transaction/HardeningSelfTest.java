package id.vephilim.economy.transaction;
import java.util.UUID;

public final class HardeningSelfTest {
    private static int checks;
    private static void check(boolean value) { if (!value) throw new AssertionError("hardening check "+checks); checks++; }
    public static void main(String[] args) {
        UUID a=UUID.randomUUID(),b=UUID.randomUUID();
        var gate=new TransactionGate(100);
        long start=1_000_000_000L;
        check(gate.enter(a,start));
        check(gate.active());
        check(!gate.enter(a,start));
        check(!gate.enter(b,start));
        gate.forget(a);
        check(gate.active());
        check(!gate.enter(b,start));
        gate.leave(a);
        check(!gate.active());
        check(gate.tracked()==0);
        check(gate.enter(a,start));
        gate.leave(a);
        check(!gate.enter(a,start+99_999_999L));
        check(gate.enter(a,start+100_000_000L));
        gate.leave(a);
        check(gate.enter(b,start+100_000_000L));
        gate.close();
        check(gate.closed());
        check(gate.active());
        check(!gate.enter(a,start+200_000_000L));
        gate.leave(b);
        check(!gate.active());
        check(gate.tracked()==0);
        check(!gate.enter(b,start+300_000_000L));
        var zero=new TransactionGate(0);
        check(zero.enter(a,0)); zero.leave(a);
        check(zero.enter(a,0)); zero.leave(a);
        zero.forget(a); check(zero.tracked()==0);
        check(JournalEvidence.isEvidence(a+".yml"));
        check(JournalEvidence.isEvidence(a+".tmp"));
        check(JournalEvidence.isEvidence("broken.tmp"));
        check(!JournalEvidence.isEvidence("readme.txt"));
        check(JournalEvidence.matches(a+".yml",a));
        check(JournalEvidence.matches(a+".tmp",a));
        check(!JournalEvidence.matches(b+".tmp",a));
        check(!JournalEvidence.matches("broken.tmp",a));
        System.out.println("HARDENING_SELF_TEST_PASS ("+checks+" checks; pure gate and evidence classification, not Paper runtime)");
    }
}
