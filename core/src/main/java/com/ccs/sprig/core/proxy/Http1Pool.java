package com.ccs.sprig.core.proxy;

import java.io.*;
import java.net.Socket;
import java.util.*;
import java.util.function.Consumer;

/** Four idle HTTP/1 sockets, 15-second monotonic idle TTL; request-local leases own cancellation. */
final class Http1Pool {
    static final int MAX_IDLE=4;
    static final long IDLE_NANOS=java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
    private final ArrayDeque<Entry> idle=new ArrayDeque<>();
    private final Consumer<Socket> disposer;
    private final java.util.function.LongSupplier clock;
    private boolean enabled=true;
    Http1Pool(Consumer<Socket> disposer){this(disposer,System::nanoTime);}
    Http1Pool(Consumer<Socket> disposer,java.util.function.LongSupplier clock){this.disposer=disposer;this.clock=clock;}
    synchronized void enable(){enabled=true;}
    synchronized Lease borrow(String key){
        long now=clock.getAsLong();Entry chosen=null;
        for(Iterator<Entry> i=idle.iterator();i.hasNext();){Entry e=i.next();if(e.socket.isClosed()||now-e.idleSince>=IDLE_NANOS){i.remove();discard(e);}else if(chosen==null&&e.key.equals(key)){i.remove();chosen=e;}}
        return new Lease(key,chosen);
    }
    synchronized void stop(){enabled=false;for(Entry e:idle)discard(e);idle.clear();}
    private synchronized void offer(Entry entry){
        if(!enabled||entry.socket.isClosed()){discard(entry);return;}
        while(idle.size()>=MAX_IDLE)discard(idle.removeFirst());entry.idleSince=clock.getAsLong();idle.addLast(entry);
    }
    private void discard(Entry entry){if(entry!=null&&entry.socket!=null)disposer.accept(entry.socket);}
    private static final class Entry {
        final String key;Socket socket;BufferedInputStream input;long idleSince;
        Entry(String key){this.key=key;}
    }
    final class Lease implements Closeable {
        private Entry owned;private boolean closed;
        Lease(String key,Entry entry){owned=entry==null?new Entry(key):entry;}
        synchronized Socket socket(){return owned==null?null:owned.socket;}
        synchronized BufferedInputStream input(){return owned==null?null:owned.input;}
        synchronized void socket(Socket socket)throws IOException{
            if(closed||owned==null){disposer.accept(socket);throw new InterruptedIOException("Request cancelled before socket ownership transfer");}owned.socket=socket;
        }
        synchronized void input(BufferedInputStream input)throws IOException{if(closed||owned==null)throw new InterruptedIOException("Request cancelled");owned.input=input;}
        void release(boolean reusable){
            Entry entry;synchronized(this){if(closed)return;closed=true;entry=owned;owned=null;}
            // The old token now sees a detached lease. A later cancellation cannot touch a new borrower.
            if(reusable&&entry!=null&&entry.input!=null)offer(entry);else discard(entry);
        }
        @Override public void close(){Entry entry;synchronized(this){if(closed)return;closed=true;entry=owned;owned=null;}discard(entry);}
    }
}
