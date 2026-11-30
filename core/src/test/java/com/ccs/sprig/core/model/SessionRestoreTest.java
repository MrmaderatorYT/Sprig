package com.ccs.sprig.core.model;
import com.ccs.sprig.core.memory.MemoryBudget;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class SessionRestoreTest {
    private Exchange exchange(int marker){Exchange e=new Exchange();e.timeMillis=marker;e.requestBody=new byte[]{(byte)marker};return e;}
    @Test public void restoresNewestFirstFreshIdsAndDefensiveBodies(){SessionStore s=new SessionStore(4,100);s.record(exchange(9));long old=s.snapshot().get(0).id;Exchange a=exchange(2),b=exchange(1);s.replaceSnapshot(List.of(a,b));assertEquals(2,s.size());assertEquals(2,s.snapshot().get(0).timeMillis);assertEquals(1,s.snapshot().get(1).timeMillis);assertTrue(s.snapshot().get(1).id>old);a.requestBody[0]=0;assertEquals(2,s.snapshot().get(0).requestBody[0]);long newest=s.snapshot().get(0).id;s.record(exchange(3));assertTrue(s.snapshot().get(0).id>newest);}
    @Test public void replacesWithoutTemporaryDoubleReservation(){MemoryBudget budget=new MemoryBudget(700);SessionStore s=new SessionStore(2,100,budget);s.record(exchange(1));s.record(exchange(2));s.replaceSnapshot(List.of(exchange(3),exchange(4)));assertEquals(642,budget.snapshot().usedBytes);s.clear();assertEquals(0,budget.snapshot().usedBytes);}
    @Test public void sharedPressureAndCountFailurePreserveOldHistory(){MemoryBudget budget=new MemoryBudget(700);SessionStore s=new SessionStore(2,100,budget);s.record(exchange(1));MemoryBudget.Reservation other=budget.tryReserve(MemoryBudget.Category.INTRUDER,200);try{s.replaceSnapshot(List.of(exchange(2),exchange(3)));fail();}catch(IllegalStateException expected){}assertEquals(1,s.snapshot().get(0).timeMillis);assertEquals(521,budget.snapshot().usedBytes);try{s.replaceSnapshot(List.of(exchange(2),exchange(3),exchange(4)));fail();}catch(IllegalArgumentException expected){}assertEquals(1,s.size());other.close();}
}
