package io.mikudream.nativedesk;

import java.util.HashMap;

/** Pure Java ownership book. Generations isolate unplug/replug and invalidate in-flight checks.
 * A lease is permission to target a borrowed display, never ownership of the output. */
final class DisplayLease {
    private static final class State { long generation, issued, delivered, until; }
    static final class Ticket {
        final int display; final long generation, sequence;
        Ticket(int id,long gen,long seq){display=id; generation=gen; sequence=seq;}
    }
    private final HashMap<Integer,State> states = new HashMap<>();
    private long generations;
    synchronized Ticket begin(int id){
        if(id<=0)throw new IllegalArgumentException("Cannot borrow primary/invalid display");
        State s=states.get(id); if(s==null){s=new State();s.generation=++generations;states.put(id,s);}
        return new Ticket(id,s.generation,++s.issued);
    }
    synchronized boolean complete(Ticket t,boolean allowed,long now){
        State s=states.get(t.display); if(s==null||s.generation!=t.generation)return false;
        if(t.sequence>=s.delivered){s.delivered=t.sequence;s.until=allowed?now+8000:0;}
        return allowed && s.until>now;
    }
    synchronized boolean active(int id,long now){ State s=states.get(id); return s!=null&&s.until>now; }
    synchronized void forget(int id){states.remove(id);}
}
