package com.rg8.mobile;

import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Measures the real card offscreen; never creates a GPS fix or opens/modifies a project. */
@RunWith(AndroidJUnit4.class)
public final class MapControlsLayoutDeviceTest {
    @Test public void completeCoordinatesFitAtNormalAndLargerSystemText() throws Exception {
        Instrumentation instrumentation=InstrumentationRegistry.getInstrumentation();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        instrumentation.runOnMainSync(()->{
            try {
                for(int width:new int[]{320,384}) for(float font:new float[]{1f,1.3f}) {
                    Context target=instrumentation.getTargetContext();
                    Configuration config=new Configuration(target.getResources().getConfiguration());
                    config.screenWidthDp=width;config.fontScale=font;
                    Context context=target.createConfigurationContext(config);
                    ActivityInfo info=new ActivityInfo();info.applicationInfo=target.getApplicationInfo();
                    info.packageName=target.getPackageName();info.name=MainActivity.class.getName();
                    MainActivity activity=(MainActivity)new Instrumentation().newActivity(MainActivity.class,
                            context,null,null,new Intent(context,MainActivity.class),info,"RG8 layout",null,null,null);
                    activity.setTheme(android.R.style.Theme_Material_NoActionBar);
                    LinearLayout page=new LinearLayout(activity);page.setOrientation(LinearLayout.VERTICAL);
                    Method builder=MainActivity.class.getDeclaredMethod("buildCoordinateCard",LinearLayout.class);
                    builder.setAccessible(true);builder.invoke(activity,page);
                    ((TextView)field(activity,"coordinateX")).setText("831334.975");
                    ((TextView)field(activity,"coordinateY")).setText("10000000.000");
                    ((TextView)field(activity,"coordinateZ")).setText("1234.567");
                    ((TextView)field(activity,"coordinateStatus")).setText("GNSS Android · Z estimasi EGM96 · meter\nMenunggu data navigasi GPS.");
                    float density=context.getResources().getDisplayMetrics().density;
                    int pixels=Math.round(width*density);
                    page.measure(View.MeasureSpec.makeMeasureSpec(pixels,View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                    page.layout(0,0,pixels,page.getMeasuredHeight());
                    for(String name:new String[]{"coordinateX","coordinateY","coordinateZ"}) {
                        TextView value=(TextView)field(activity,name);
                        assertNotNull(value.getLayout());
                        float available=value.getWidth()-value.getCompoundPaddingLeft()-value.getCompoundPaddingRight();
                        assertTrue(name+" clips at width="+width+", font="+font
                                        +", line="+value.getLayout().getLineWidth(0)+", available="+available,
                                value.getLayout().getLineWidth(0)<=available+.5f);
                        assertEquals(0,value.getLayout().getEllipsisCount(0));
                    }
                    Button save=(Button)field(activity,"savePosition");
                    assertTrue(save.getMeasuredHeight()>=Math.round(48*density));
                    assertTrue(save.getMeasuredWidth()>=Math.round(48*density));
                    TextView status=(TextView)field(activity,"coordinateStatus");
                    assertNotNull(status.getLayout());
                    assertTrue(status.getLineCount()>=2);
                    assertTrue("Source and datum text clips vertically",status.getLayout().getHeight()
                            <=status.getHeight()-status.getCompoundPaddingTop()-status.getCompoundPaddingBottom());
                }
            } catch(Throwable error) {failure.set(error);}
        });
        if(failure.get()!=null)throw new AssertionError("Offscreen coordinate layout failed",failure.get());
    }

    private static Object field(MainActivity activity,String name)throws Exception {
        Field field=MainActivity.class.getDeclaredField(name);field.setAccessible(true);return field.get(activity);
    }
}
