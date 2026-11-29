package io.opentrace.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SpanConcurrencyTest{
    @Test
    void freshSpanHasEmptyNonNullAttributes(){
        assertNotNull(new Span().getAttributes());
        assertTrue(new Span().getAttributes().isEmpty());
    }

    @Test
    void attributesSnapshotIsReadOnly(){
        Span s=new Span();
        s.putAttribute("a",1);
        assertThrows(UnsupportedOperationException.class,()->s.getAttributes().put("b",2));
    }

    @Test
    void concurrentAttributeWritesAreNotLost() throws Exception{
        Span s=new Span();
        List<Thread> threads=new ArrayList<>();
        for(int t=0;t<8;t++){
            final int id=t;
            Thread th=new Thread(()->{for(int i=0;i<500;i++){s.putAttribute("k"+id+"-"+i,i);}});
            threads.add(th);th.start();
        }
        for(Thread th:threads){th.join();}
        assertEquals(4000,s.getAttributes().size());
    }

    @Test
    void concurrentLinksAndEventsAreNotLost() throws Exception{
        Span s=new Span();
        List<Thread> threads=new ArrayList<>();
        for(int t=0;t<8;t++){
            Thread th=new Thread(()->{for(int i=0;i<250;i++){s.addLink(TraceId.fromLong(1),i);s.addEvent("e");}});
            threads.add(th);th.start();
        }
        for(Thread th:threads){th.join();}
        assertEquals(2000,s.getLinks().size());
        assertEquals(2000,s.getEvents().size());
    }

    @Test
    void eventsSnapshotIsReadOnly(){
        Span s=new Span();
        s.addEvent("event");
        assertThrows(UnsupportedOperationException.class,()->s.getEvents().add(new SpanEvent("external",0)));
    }

    @Test
    void linksSnapshotIsReadOnly(){
        Span s=new Span();
        s.addLink(TraceId.fromLong(1),2);
        assertThrows(UnsupportedOperationException.class,()->s.getLinks().add(new SpanLink(TraceId.fromLong(3),4)));
    }

    @Test
    void mutationsConcurrentWithFinishRemainConsistent() throws Exception{
        Span s=new Span();
        s.start();
        int writers=3;
        int writesPerWriter=500;
        java.util.concurrent.CountDownLatch ready=new java.util.concurrent.CountDownLatch(writers+1);
        java.util.concurrent.CountDownLatch start=new java.util.concurrent.CountDownLatch(1);
        List<Thread> threads=new ArrayList<>();
        for(int t=0;t<writers;t++){
            final int id=t;
            Thread th=new Thread(()->{
                ready.countDown();
                try{
                    start.await();
                    for(int i=0;i<writesPerWriter;i++){
                        s.putAttribute("writer-"+id+"-"+i,i);
                        s.addEvent("event-"+id);
                        s.addLink(TraceId.fromLong(1),i);
                    }
                }catch(InterruptedException e){
                    Thread.currentThread().interrupt();
                }
            });
            threads.add(th);
            th.start();
        }
        Thread finisher=new Thread(()->{
            ready.countDown();
            try{
                start.await();
                s.finish();
            }catch(InterruptedException e){
                Thread.currentThread().interrupt();
            }
        });
        threads.add(finisher);
        finisher.start();
        assertTrue(ready.await(5,java.util.concurrent.TimeUnit.SECONDS));
        start.countDown();
        for(Thread th:threads){
            th.join(5000);
            assertFalse(th.isAlive(),"Thread did not finish");
        }
        assertEquals(writers*writesPerWriter,s.getAttributes().size());
        assertEquals(writers*writesPerWriter,s.getEvents().size());
        assertEquals(writers*writesPerWriter,s.getLinks().size());
        assertTrue(s.getDuration()>=0);
        assertTrue(s.getEndEpochNanos()>=s.getStartEpochNanos());
    }
}