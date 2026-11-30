package com.ccs.sprig.core.intruder;

import com.ccs.sprig.core.model.Exchange;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import static org.junit.Assert.*;

public class RetryAfterTest {
    @After public void cleanup()throws Exception{IntruderAttack attack=IntruderEngine.latest();if(attack!=null&&!attack.isTerminal()){attack.cancel();IntruderAttackTest.await(attack);}}
    @Test public void parsesSecondsDatesDuplicateMaximumAndMalformedBounds(){
        long now=Instant.parse("2026-11-28T10:00:00Z").toEpochMilli();
        assertEquals(2000,RetryAfter.delayMillis("HTTP/1.1 429 Too Many\r\nrEtRy-AfTeR: 2\r\n\r\n",now));
        assertEquals(3000,RetryAfter.delayMillis("Retry-After: Sat, 28 Nov 2026 10:00:03 GMT\r\n",now));
        assertEquals(0,RetryAfter.delayMillis("Retry-After: Sat, 28 Nov 2026 09:59:59 GMT\r\n",now));
        assertEquals(60000,RetryAfter.delayMillis("Retry-After: "+"9".repeat(100)+"\r\n",now));
        assertEquals(5000,RetryAfter.delayMillis("Retry-After: 2\r\nRetry-After: 5\r\n",now));
        assertEquals(1000,RetryAfter.delayMillis("Retry-After: -1\r\nRetry-After: invalid\r\n",now));
        assertEquals(1000,RetryAfter.delayMillis("x".repeat(65537),now));
    }
    @Test public void cooldownIsOptInAndSharedAcrossAllWorkers()throws Exception{
        List<Long> starts=Collections.synchronizedList(new ArrayList<>());AtomicInteger n=new AtomicInteger();
        IntruderAttack attack=new IntruderEngine((url,raw,protocol)->{starts.add(System.nanoTime());Exchange e=IntruderAttackTest.response(raw);if(n.getAndIncrement()==0){e.status=429;e.responseHeaders="HTTP/1.1 429 Too Many\r\nRetry-After: 1\r\n\r\n";}return e;}).start(IntruderAttackTest.config(3).concurrency(3).intervalMillis(100).respectRetryAfter(true).build());
        IntruderAttackTest.await(attack);assertEquals(3,starts.size());for(int i=1;i<starts.size();i++)assertTrue("All workers must honor the global deadline",TimeUnit.NANOSECONDS.toMillis(starts.get(i)-starts.get(0))>=900);
        AtomicInteger calls=new AtomicInteger();IntruderAttack disabled=new IntruderEngine((url,raw,protocol)->{calls.incrementAndGet();Exchange e=IntruderAttackTest.response(raw);e.status=429;e.responseHeaders="Retry-After: 60\r\n";return e;}).start(IntruderAttackTest.config(2).build());IntruderAttackTest.await(disabled);assertEquals(2,calls.get());
    }
    @Test public void cancelWakesLongCooldownWithoutSendingMoreRequests()throws Exception{
        AtomicInteger calls=new AtomicInteger();IntruderAttack attack=new IntruderEngine((url,raw,protocol)->{calls.incrementAndGet();Exchange e=IntruderAttackTest.response(raw);e.status=503;e.responseHeaders="Retry-After: 60\r\n";return e;}).start(IntruderAttackTest.config(3).respectRetryAfter(true).build());
        IntruderAttackTest.completed(attack,1);long start=System.nanoTime();attack.cancel();IntruderAttackTest.await(attack);assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start)<1000);assertEquals(1,calls.get());assertEquals(IntruderAttack.State.CANCELLED,attack.state());
    }
    @Test public void noStateChangingMethodIsRetriedOnServerFailure()throws Exception{
        for(String method:List.of("POST","PUT","DELETE","PATCH")){
            AtomicInteger sent=new AtomicInteger();byte[] raw=IntruderPlanTest.raw(method+" /?x=§x§ HTTP/1.1\r\nHost: fixture.test\r\n\r\n");
            IntruderConfig config=new IntruderConfig.Builder("http://fixture.test/",raw).payloadSets(List.of(PayloadSource.ofLines("one"))).requestBudget(3).concurrency(1).intervalMillis(0).retries(2).respectRetryAfter(true).build();
            IntruderAttack attack=new IntruderEngine((url,request,protocol)->{sent.incrementAndGet();Exchange e=IntruderAttackTest.response(request);e.status=503;e.responseHeaders="Retry-After: 0\r\n";return e;}).start(config);
            IntruderAttackTest.await(attack);assertEquals(method,1,sent.get());assertEquals(1,attack.results().get(0).attempts);
        }
    }
}
