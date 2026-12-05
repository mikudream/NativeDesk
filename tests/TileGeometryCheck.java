package io.mikudream.nativedesk.hooks;

public final class TileGeometryCheck {
    private static void eq(int a, int b){if(a!=b)throw new AssertionError(a+" != "+b);}
    public static void main(String[] args){
        eq(TileGeometry.logicalExtent(1280,.7f),1829); eq(TileGeometry.logicalExtent(1440,.7f),2057);
        for(float scale:new float[]{.5f,.7f,.85f,1f})for(int width:new int[]{1919,1920,2560}){
            int left=width/2,right=width-left;
            eq(Math.round(TileGeometry.logicalExtent(left,scale)*scale),left);
            eq(Math.round(TileGeometry.logicalExtent(right,scale)*scale),right);
        }
        for(float invalid:new float[]{0f,-1f,.1f,1.5f,Float.NaN,Float.POSITIVE_INFINITY}){
            try{TileGeometry.logicalExtent(1280,invalid);throw new AssertionError("invalid scale accepted");}catch(IllegalArgumentException expected){}
        }
        System.out.println("PASS: measured 2560x1440 geometry, odd/even split widths, varying scales and invalid input");
    }
}
