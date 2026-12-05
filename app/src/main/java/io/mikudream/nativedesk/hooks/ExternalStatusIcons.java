package io.mikudream.nativedesk.hooks;

import android.app.ActivityManager;
import android.content.*;
import android.graphics.Rect;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import java.util.*;
import de.robv.android.xposed.*;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

/** Visual mask on specific children of a confirmed EXTERNAL status bar. No data/filter,
 * notification-listener privilege, global visibility mutation or status bar window removal. */
final class ExternalStatusIcons {
    private static final String UI="com.android.systemui", APP="io.mikudream.nativedesk", ACTION=APP+".GESTURE_SESSION";
    private final WeakHashMap<View,Bar> bars=new WeakHashMap<>();
    private final Handler main=new Handler(Looper.getMainLooper());
    private int output=-1;
    private final Runnable expire=()->change(-1);
    private void change(int id){output=id;for(Bar b:new ArrayList<>(bars.values()))b.enable(id>0 && b.id==id);}
    static void install(LoadPackageParam lp){
        ExternalStatusIcons state=new ExternalStatusIcons();
        Class<?> bar=XposedHelpers.findClass("com.android.systemui.statusbar.phone.PhoneStatusBarView",lp.classLoader);
        Class<?> app=XposedHelpers.findClass(lp.appInfo.className,lp.classLoader);
        try {
            NativeDeskHooks.hook(bar.getDeclaredMethod("onAttachedToWindow"),new XC_MethodHook(){
                @Override protected void afterHookedMethod(MethodHookParam p){NativeDeskHooks.safe("attach external icon mask",()->{
                    View v=(View)p.thisObject; Display d=v.getDisplay(); if(d==null || d.getDisplayId()<=0 || (Integer)XposedHelpers.callMethod(d,"getType")!=2)return;
                    Bar b=new Bar(v,d.getDisplayId()); state.bars.put(v,b); b.enable(state.output==b.id);
                });}
            });
            NativeDeskHooks.hook(bar.getDeclaredMethod("onDetachedFromWindow"),new XC_MethodHook(){
                @Override protected void beforeHookedMethod(MethodHookParam p){Bar b=state.bars.remove((View)p.thisObject);if(b!=null)b.enable(false);}
            });
            NativeDeskHooks.hook(app.getMethod("onCreate"),new XC_MethodHook(){
                @Override protected void afterHookedMethod(MethodHookParam p){if(!p.hasThrowable()&&app.isInstance(p.thisObject))NativeDeskHooks.safe("icon mask registration",()->state.register((Context)p.thisObject));}
            });
        } catch(ReflectiveOperationException missing){NativeDeskHooks.log("icon mask unavailable: "+missing);}
    }
    private void register(Context c){
        BroadcastReceiver r=new BroadcastReceiver(){@Override public void onReceive(Context ctx,Intent i){
            try{
                if(!ACTION.equals(i.getAction())||!UI.equals(i.getPackage()))return;
                int user=(Integer)XposedHelpers.callMethod(this,"getSendingUserId");
                if(user!=(Integer)XposedHelpers.callStaticMethod(ActivityManager.class,"getCurrentUser")){change(-1);return;}
                Object handle=XposedHelpers.callStaticMethod(UserHandle.class,"of",user);
                Context uc=(Context)XposedHelpers.callMethod(ctx,"createContextAsUser",handle,0);
                int id=i.getIntExtra("displayId",-1); boolean hide=i.getBooleanExtra("hideExternalIcons",false) && id>0 && Settings.Secure.getInt(uc.getContentResolver(),"mirror_built_in_display",-1)==0;
                main.removeCallbacks(expire); change(hide?id:-1); if(hide)main.postDelayed(expire,8000);
            }catch(RuntimeException denied){change(-1);}
        }};
        XposedHelpers.callMethod(c,"registerReceiverAsUser",r,XposedHelpers.getStaticObjectField(UserHandle.class,"ALL"),new IntentFilter(ACTION),APP+".permission.QUERY_DESKTOP",null,Context.RECEIVER_EXPORTED);
    }
    private static final class Bar implements ViewTreeObserver.OnPreDrawListener {
        final View root; final int id; boolean enabled;
        final Set<Integer> areas=new HashSet<>(), icons=new HashSet<>();
        final Map<View,Rect> saved=new IdentityHashMap<>();
        final Rect empty=new Rect(), scratch=new Rect();
        final String description;
        Bar(View root,int id){this.root=root;this.id=id;
            for(String n:new String[]{"notification_icon_area","fullscreen_notification_icon_area","notificationIcons","connected_display_chip","network_speed_container","network_speed_number","network_speed_unit","fullscreen_network_speed_view"})add(areas,n,"id");
            for(String n:new String[]{"stat_sys_connected_display","miui_stat_sys_connected_display","ic_external_display"})add(icons,n,"drawable");
            int desc=res("connected_display_icon_desc","string");description=desc==0?null:root.getResources().getString(desc);
        }
        int res(String name,String type){return root.getResources().getIdentifier(name,type,UI);}
        void add(Set<Integer> ids,String n,String type){int v=res(n,type);if(v!=0)ids.add(v);}
        void enable(boolean value){if(enabled==value)return;enabled=value;
            if(value){root.getViewTreeObserver().addOnPreDrawListener(this);root.invalidate();}
            else{if(root.getViewTreeObserver().isAlive())root.getViewTreeObserver().removeOnPreDrawListener(this);for(View v:new ArrayList<>(saved.keySet()))restore(v);root.invalidate();}
        }
        boolean matches(View v){if(areas.contains(v.getId()) || "com.android.systemui.statusbar.views.NetworkSpeedView".equals(v.getClass().getName()))return true;
            if(v instanceof android.widget.ImageView){
                if(description!=null && description.contentEquals(v.getContentDescription()==null?"":v.getContentDescription()))return true;
                try{if(icons.contains((Integer)XposedHelpers.getIntField(v,"mResource")))return true;
                    // StatusBarIconView commonly receives an Icon object rather than setImageResource().
                    if(v.getClass().getSimpleName().equals("StatusBarIconView")){
                        Object model=XposedHelpers.getObjectField(v,"mIcon");
                        if(model!=null && XposedHelpers.getObjectField(model,"icon") instanceof android.graphics.drawable.Icon i && i.getType()==android.graphics.drawable.Icon.TYPE_RESOURCE && UI.equals(i.getResPackage()) && icons.contains(i.getResId()))return true;
                    }
                }catch(Throwable ignored){}
            }return false;
        }
        void restore(View v){Rect old=saved.remove(v);if(v.getClipBounds(scratch)&&scratch.isEmpty())v.setClipBounds(old);}
        void visit(View v){if(matches(v)){
            boolean has=v.getClipBounds(scratch);
            if(!saved.containsKey(v)||!has||!scratch.isEmpty())saved.put(v,has?new Rect(scratch):null);
            if(!has||!scratch.isEmpty())v.setClipBounds(empty); return;
        }if(saved.containsKey(v))restore(v);
        if(v instanceof ViewGroup g)for(int i=0;i<g.getChildCount();i++)visit(g.getChildAt(i));}
        public boolean onPreDraw(){Display d=root.getDisplay();if(d==null||d.getDisplayId()!=id){enable(false);return true;}
            visit(root); for(Iterator<View> it=saved.keySet().iterator();it.hasNext();){View v=it.next();if(!v.isAttachedToWindow()||v.getRootView()!=root.getRootView()){Rect old=saved.get(v);it.remove();if(v.getClipBounds(scratch)&&scratch.isEmpty())v.setClipBounds(old);}}return true;}
    }
}
