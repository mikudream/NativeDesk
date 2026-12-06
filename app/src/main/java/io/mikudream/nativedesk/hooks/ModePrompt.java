package io.mikudream.nativedesk.hooks;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Dialog;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.view.Display;
import android.view.View;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashMap;
import java.util.WeakHashMap;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** SystemUI only. Strong connection-scoped references, never reconstructed from an id. */
final class ModePrompt extends BroadcastReceiver implements DisplayManager.DisplayListener {
    private static final String UI = "com.android.systemui", APP = "io.mikudream.nativedesk";
    private static final String ACTION = APP + ".REOPEN_MODE_PICKER", PERM = APP + ".permission.QUERY_DESKTOP";
    private static final String SWITCH = "android.intent.action.USER_SWITCHED";
    private static final String VM = UI + ".display.ui.viewmodel.ConnectingDisplayViewModel";
    private static final String WRAPPER = UI + ".display.domain.interactor.ConnectedDisplayInteractorImpl$toInteractorPendingDisplay$1";
    private static final String TAG = APP + ".modePromptLease";
    private Context app;
    private DisplayManager dm;
    private Method show;
    private Class<?> origin;
    private boolean ready;
    // Access only on SystemUI main. A retired repository object must not rebind on the next attach.
    private final HashMap<Integer, Live> live = new HashMap<>();
    private final WeakHashMap<Object, Boolean> retired = new WeakHashMap<>();
    private static final class Live {
        final Object vm, wrapper, repositoryPending;
        final int id, user; final String unique;
        boolean concurrent, awaitingAdd; long lastIssued = -1;
        Dialog owned;
        Live(Object v, Object w, Object r, int i, String uid, int u, boolean c, boolean pending) {
            vm=v; wrapper=w; repositoryPending=r; id=i; unique=uid; user=u; concurrent=c; awaitingAdd=pending;
        }
    }
    // A listener from the previous sheet can receive a delayed dismiss after another sheet opens.
    // Bind to that exact sheet, and do not keep the SystemUI object graph alive via Xposed's map.
    private static final class Ticket {
        final java.lang.ref.WeakReference<Live> lease;
        final java.lang.ref.WeakReference<Dialog> sheet;
        Ticket(Live l,Dialog d){lease=new java.lang.ref.WeakReference<>(l);sheet=new java.lang.ref.WeakReference<>(d);}
    }
    static void install(LoadPackageParam lp) {
        if (!UI.equals(lp.packageName) || !UI.equals(lp.processName)) return;
        ModePrompt broker = new ModePrompt();
        Class<?> appClass = XposedHelpers.findClass(lp.appInfo != null && lp.appInfo.className != null
                ? lp.appInfo.className : UI + ".SystemUIApplication", lp.classLoader);
        Method create = XposedHelpers.findMethodExact(appClass, "onCreate");
        NativeDeskHooks.hook(create,new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam p) {
                if (!p.hasThrowable() && appClass.isInstance(p.thisObject) && broker.app == null)
                    NativeDeskHooks.safe("mode picker registration", () -> broker.register((Context)p.thisObject,lp.classLoader));
            }
        });
    }
    private void register(Context c, ClassLoader loader) {
        app=c; dm=c.getSystemService(DisplayManager.class);
        Handler main=new Handler(Looper.getMainLooper());
        Object all = XposedHelpers.getStaticObjectField(UserHandle.class,"ALL");
        XposedHelpers.callMethod(c,"registerReceiverAsUser",this,all,new IntentFilter(ACTION),PERM,main,Context.RECEIVER_EXPORTED);
        if (!"myron".equals(Build.DEVICE) || !"OS4.0.6.0.XPMCNXM".equals(Build.VERSION.INCREMENTAL) || dm==null) return;
        try {
            Class<?> vm=XposedHelpers.findClass(VM,loader), wrapper=XposedHelpers.findClass(WRAPPER,loader);
            origin=XposedHelpers.findClass(VM+"$start$2",loader);
            Method handle=vm.getDeclaredMethod("access$handleNewPendingDisplay",vm,wrapper,boolean.class,boolean.class,
                    XposedHelpers.findClass("kotlin.coroutines.jvm.internal.ContinuationImpl",loader));
            show=vm.getDeclaredMethod("showConnectionDialog",wrapper,boolean.class,boolean.class,boolean.class);
            if (!Modifier.isStatic(handle.getModifiers()) || handle.getReturnType()!=Object.class
                    || Modifier.isStatic(show.getModifiers()) || show.getReturnType()!=void.class) return;
            show.setAccessible(true);
            Class<?> sheetType=vm.getDeclaredField("dialog").getType();
            Class<?> delegateType=XposedHelpers.findClass(UI+".display.ui.view.ExternalDisplayConnectionDialogDelegate",loader);
            if(!Dialog.class.isAssignableFrom(sheetType) || !sheetType.getDeclaredField("delegate").getType().isAssignableFrom(delegateType))return;
            for(String f:new String[]{"onStartDesktopClickListener","onStartMirroringClickListener","onCancelClickListener"})
                if(delegateType.getDeclaredField(f).getType()!=View.OnClickListener.class)return;
            // Physical CONNECTED/DISCONNECTED differs from logical ADDED/REMOVED on this build.
            long physical = (Long)XposedHelpers.getStaticObjectField(DisplayManager.class,"PRIVATE_EVENT_TYPE_DISPLAY_CONNECTION_CHANGED");
            XposedHelpers.callMethod(dm,"registerDisplayListener",this,main,3L,physical);
            XposedHelpers.callMethod(c,"registerReceiverAsUser",new BroadcastReceiver(){
                @Override public void onReceive(Context context, Intent i) {
                    if (SWITCH.equals(i.getAction())) for (int id:new java.util.ArrayList<>(live.keySet())) forget(id);
                }
            },all,new IntentFilter(SWITCH),null,main,Context.RECEIVER_NOT_EXPORTED);
            // The stock dismiss listener calls the original cancel listener asynchronously. Tag ONLY
            // listeners from sheets we reopened; stale callbacks must not touch a replacement display/dialog.
            for (String suffix:new String[]{"$showConnectionDialog$delegate$2","$showConnectionDialog$delegate$4"}) {
                Class<?> listenerType=XposedHelpers.findClass(VM+suffix,loader);
                if(listenerType.getDeclaredField("$this_showConnectionDialog").getType()!=wrapper
                        || listenerType.getDeclaredField("this$0").getType()!=vm)return;
                Method click=listenerType.getDeclaredMethod("onClick",View.class);
                if (!NativeDeskHooks.hook(click,new XC_MethodHook(){
                    @Override protected void beforeHookedMethod(MethodHookParam p) {
                        Ticket t=(Ticket)XposedHelpers.getAdditionalInstanceField(p.thisObject,TAG);
                        if (t==null) return;
                        Live l=t.lease.get(); Dialog original=t.sheet.get();
                        try { if (l!=null && original!=null && l.owned==original && live.get(l.id)==l && matches(l)
                                && unlocked(l.user) && notKiosk(l.vm) && field(p.thisObject,"$this_showConnectionDialog")==l.wrapper
                                && field(l.vm,"dialog")==original) return; } catch(Throwable denied) { }
                        p.setResult(null);
                    }
                })) return;
            }
            ready=NativeDeskHooks.hook(handle,new XC_MethodHook(){
                @Override protected void beforeHookedMethod(MethodHookParam p) {
                    // Synthetic suspend re-entry has null wrapper and a different continuation. Never post capture.
                    if (!ready || Looper.myLooper()!=Looper.getMainLooper() || p.args[1]==null || p.args[4]==null
                            || p.args[4].getClass()!=origin) return;
                    try { capture(p); } catch(Throwable ignored) { }
                }
            });
        } catch(Throwable missing) { ready=false; }
    }
    private void capture(XC_MethodHook.MethodHookParam p) {
        Object vm=p.args[0], wrapper=p.args[1], r=field(wrapper,"$this_toInteractorPendingDisplay");
        int id=XposedHelpers.getIntField(wrapper,"id"); String uid=(String)field(r,"$uniqueId");
        if (retired.containsKey(r) || !identity(wrapper,r,id,uid) || !physical(id,uid)) return;
        int user=currentUser(); Live old=live.get(id);
        if (old!=null && (old.wrapper!=wrapper || old.user!=user || old.vm!=vm)) {
            if (old.repositoryPending==r && old.user!=user) { forget(id); return; }
            forget(id);
            if (retired.containsKey(r)) return;
        }
        // First boolean is kiosk, NOT desktop support. start combines pending, kiosk, concurrent;
        // normal show call: show(wrapper, p3, desktopState.canEnterDesktopMode(), false).
        if (!Boolean.FALSE.equals(p.args[2]) || !notKiosk(vm)) { forget(id); return; }
        if(live.get(id)!=null) {live.get(id).concurrent=(Boolean)p.args[3];return;}
        live.put(id,new Live(vm,wrapper,r,id,uid,user,(Boolean)p.args[3],!enabled(id)));
    }
    private boolean enabled(int id) {
        for(Display d:dm.getDisplays()) if(d.getDisplayId()==id) return true;
        return false;
    }
    private static Object field(Object o,String name){return XposedHelpers.getObjectField(o,name);}
    private static int currentUser(){return (Integer)XposedHelpers.callStaticMethod(ActivityManager.class,"getCurrentUser");}
    private boolean unlocked(int user) {
        if(user<0 || user!=currentUser()) return false;
        Context uc=(Context)XposedHelpers.callMethod(app,"createContextAsUser",XposedHelpers.callStaticMethod(UserHandle.class,"of",user),0);
        KeyguardManager k=uc.getSystemService(KeyguardManager.class); UserManager u=uc.getSystemService(UserManager.class);
        ActivityManager am=uc.getSystemService(ActivityManager.class);
        return k!=null && !k.isDeviceLocked() && !k.isKeyguardLocked() && u!=null && u.isUserUnlocked()
                && am!=null && am.getLockTaskModeState()==ActivityManager.LOCK_TASK_MODE_NONE;
    }
    private static boolean notKiosk(Object vm) {
        return Boolean.FALSE.equals(XposedHelpers.callMethod(field(field(vm,"kioskModeRepository"),"isInKioskMode"),"getValue"));
    }
    private static boolean identity(Object wrapper,Object r,int id,String uid) {
        return id>0 && uid!=null && uid.startsWith("local:") && field(wrapper,"$this_toInteractorPendingDisplay")==r
                && XposedHelpers.getIntField(wrapper,"id")==id && XposedHelpers.getIntField(r,"id")==id
                && XposedHelpers.getIntField(r,"$id")==id && uid.equals(field(r,"$uniqueId"));
    }
    private boolean physical(int id,String uid) {
        if(dm==null || id<=0 || uid==null || !uid.startsWith("local:")) return false;
        for(Display d:dm.getDisplays("android.hardware.display.category.ALL_INCLUDING_DISABLED"))
            if(d.getDisplayId()==id) return d.isValid() && (d.getFlags() & Display.FLAG_PRIVATE)==0
                    && Integer.valueOf(2).equals(XposedHelpers.callMethod(d,"getType")) && uid.equals(XposedHelpers.callMethod(d,"getUniqueId"));
        return false;
    }
    private boolean matches(Live l){ return currentUser()==l.user && identity(l.wrapper,l.repositoryPending,l.id,l.unique) && physical(l.id,l.unique); }
    private void forget(int id) {
        Live l=live.remove(id); if(l==null) return;
        retired.put(l.repositoryPending,Boolean.TRUE);
        try { if(l.owned!=null && l.owned.isShowing()) l.owned.dismiss(); }catch(Throwable ignored){}
        l.owned=null;
    }
    public void onDisplayConnected(int id){forget(id);} // Hidden OS4 callbacks, delivered to main.
    public void onDisplayDisconnected(int id){forget(id);}
    @Override public void onDisplayRemoved(int id){forget(id);}
    @Override public void onDisplayChanged(int id){}
    @Override public void onDisplayAdded(int id){
        Live l=live.get(id); if(l==null)return;
        // Initial native enable promotes a disabled pending connection; never carry a snapshot over a second add.
        try{if(l.awaitingAdd && matches(l) && enabled(id)){l.awaitingAdd=false;return;}}catch(Throwable ignored){}
        forget(id);
    }
    @Override public void onReceive(Context c,Intent i) {
        if(!isOrderedBroadcast())return;
        setResult(Activity.RESULT_CANCELED,"invalid",null);
        try {
            if(i==null || !UI.equals(i.getPackage()) || !ACTION.equals(i.getAction()))return;
            long issued=i.getLongExtra("issued",-1),now=SystemClock.elapsedRealtime();
            if(issued<0 || issued>now || now-issued>3500) return;
            int id=i.getIntExtra("displayId",-1),user=(Integer)XposedHelpers.callMethod(this,"getSendingUserId");
            String uid=i.getStringExtra("uniqueId"); if(user!=currentUser() || user<0)return;
            if(!unlocked(user)){setResultData("locked");return;}
            if(!ready){setResultData("unsupported");return;}
            if(!physical(id,uid))return;
            Live l=live.get(id);
            if(l==null){setResultData("no_pending");return;}
            if(user!=l.user || !uid.equals(l.unique) || !matches(l)){forget(id);return;}
            if(!notKiosk(l.vm)){setResultData("locked");return;}
            Dialog old=(Dialog)field(l.vm,"dialog");
            if(old!=null && old.isShowing()){setResultData("busy");return;}
            if(issued<=l.lastIssued)return;
            l.lastIssued=issued;
            Object desktop=XposedHelpers.callMethod(field(l.vm,"desktopState"),"canEnterDesktopMode");
            if(!(desktop instanceof Boolean)){setResultData("unsupported");return;}
            // From here an original window may already exist even if reflection/readback fails.
            // Never advertise a fallback code after entry into show.
            setResultData("not_confirmed");
            show.invoke(l.vm,l.wrapper,l.concurrent,desktop,false);
            Dialog sheet=(Dialog)field(l.vm,"dialog");
            if(sheet==null || sheet==old || !sheet.isShowing())return;
            l.owned=sheet;
            Object delegate=field(sheet,"delegate");
            for(String f:new String[]{"onStartDesktopClickListener","onStartMirroringClickListener","onCancelClickListener"}) {
                Object listener=field(delegate,f);
                if(field(listener,"$this_showConnectionDialog")!=l.wrapper || field(listener,"this$0")!=l.vm) throw new IllegalStateException();
                XposedHelpers.setAdditionalInstanceField(listener,TAG,new Ticket(l,sheet));
            }
            if(!matches(l) || !notKiosk(l.vm) || !unlocked(user)){forget(id);return;}
            if(sheet.isShowing())setResult(Activity.RESULT_OK,null,null);
        }catch(Throwable unsupported){if(!"not_confirmed".equals(getResultData())) setResultData("unsupported");}
    }
}
