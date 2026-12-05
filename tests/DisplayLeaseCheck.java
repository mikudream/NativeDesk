package io.mikudream.nativedesk;

/** Host-side regression check; no device or Android stubs needed. */
public final class DisplayLeaseCheck {
    private static void check(boolean expected,String scenario){ if(!expected)throw new AssertionError(scenario); }
    public static void main(String[] args){
        DisplayLease book=new DisplayLease();
        for(int id:new int[]{0,-1}){try{book.begin(id);throw new AssertionError("primary target");}catch(IllegalArgumentException correct){}}
        DisplayLease.Ticket pending=book.begin(2), newer=book.begin(2);
        check(!book.active(2,1),"unconfirmed");
        check(book.complete(newer,true,5),"allow");
        book.complete(pending,false,6);check(book.active(2,6),"old denial cannot cancel fresh route");
        check(!book.active(2,8005),"expired");
        DisplayLease.Ticket stale=book.begin(2); book.forget(2); DisplayLease.Ticket fresh=book.begin(2);
        check(!book.complete(stale,true,9000),"stale allow after ID reuse");
        check(!book.active(2,9000),"must reconfirm replug");check(book.complete(fresh,true,9001),"replug allowed");
        DisplayLease.Ticket earlier=book.begin(2), mirror=book.begin(2);book.complete(mirror,false,9002);
        check(!book.complete(earlier,true,9003),"late allow cannot undo mirror");
        check(!book.active(0,9003),"never phone");
        System.out.println("PASS: primary rejected, confirmation, ordering, expiry, unplug/ID reuse, mirror denial");
    }
}
