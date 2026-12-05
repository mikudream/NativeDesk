package io.mikudream.nativedesk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/** Positive, short-lived confirmation from the module running in SystemUI. App processes
 * cannot reliably read the private mirror setting or public-SDK Display.getType(). */
public final class NativeOutput {
    private NativeOutput() {}
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Map<Integer, Long> VALID_UNTIL = new ConcurrentHashMap<>();
    private static boolean candidate(Context ctx, Display display) {
        if (display == null || display.getDisplayId() <= Display.DEFAULT_DISPLAY) return false;
        DisplayManager dm = ctx.getSystemService(DisplayManager.class);
        Display d = dm == null ? null : dm.getDisplay(display.getDisplayId());
        return d != null && d.isValid() && d.getState() == Display.STATE_ON &&
                (d.getFlags() & (Display.FLAG_PRIVATE | Display.FLAG_PRESENTATION)) == Display.FLAG_PRESENTATION;
    }
    public static boolean isDesktop(Context ctx, Display d) {
        return candidate(ctx,d) && VALID_UNTIL.getOrDefault(d.getDisplayId(),0L)>SystemClock.elapsedRealtime();
    }
    /** Does not block the main thread. No receiver/module, timeout or denial means no desktop. */
    public static void confirm(Context ctx, Display d, Consumer<Boolean> callback) {
        if(Looper.myLooper()!=Looper.getMainLooper()){ MAIN.post(()->confirm(ctx,d,callback)); return; }
        if(!candidate(ctx,d)){ if(d!=null) VALID_UNTIL.remove(d.getDisplayId()); callback.accept(false); return; }
        int id=d.getDisplayId(); Context app=ctx.getApplicationContext();
        class Result extends BroadcastReceiver implements Runnable {
            boolean done;
            void complete(boolean ok){ if(done)return; done=true; MAIN.removeCallbacks(this);
                ok = ok && candidate(app,d);
                if(ok) VALID_UNTIL.put(id,SystemClock.elapsedRealtime()+8000); else VALID_UNTIL.remove(id);
                callback.accept(ok);
            }
            @Override public void onReceive(Context c, Intent i){complete(getResultCode()==Activity.RESULT_OK);}
            @Override public void run(){complete(false);}
        }
        Result result=new Result(); MAIN.postDelayed(result,3500);
        Intent req=new Intent("io.mikudream.nativedesk.QUERY_DESKTOP").setPackage("com.android.systemui").putExtra("displayId",id);
        try { app.sendOrderedBroadcast(req,null,result,MAIN,Activity.RESULT_CANCELED,null,null); }
        catch(RuntimeException denied){result.complete(false);}
    }
}
