// TabletConnect contributors, 2026: adapted for the standalone public edition. See NOTICE.md.
package local.tabletshare;

public final class HubLayoutSmoke {
    private static void require(boolean ok) { if (!ok) throw new AssertionError("device center layout"); }

    public static void main(String[] args) {
        // Pad 4: previous content cap of 820dp minus 48dp padding left the third
        // device behind the dock. The new rail owns a separate column.
        require(HubLayout.columns(772,1,3)==2);
        require(HubLayout.rail(1097,630,1));
        require(HubLayout.columns(1097-96-48,1,3)==3);
        require(HubLayout.columns(1097-96-48,1,2)==2);
        require(!HubLayout.rail(686,1040,1));
        require(HubLayout.columns(686-48,1,3)==2);
        require(HubLayout.columns(686-48,1.5f,3)==1);
        require(!HubLayout.rail(840,300,1));
        require(HubLayout.pairedActions(560,1));
        require(!HubLayout.pairedActions(560,1.5f));
        int checks=0;
        for (int w=220;w<=1400;w+=4) for (int count=1;count<=8;count++)
            for(float scale:new float[]{.85f,1f,1.15f,1.3f,1.5f,2f}){
                int cols=HubLayout.columns(w,scale,count);
                require(cols>=1 && cols<=Math.min(count,3));
                float usable=(w-10f*(cols-1))/cols-28-12;
                if(cols>1)require(usable/3 >= Math.max(48,56*scale));
                if(HubLayout.pairedActions(w,scale))require((w-10)/2f-140>=112*scale);
                checks++;
            }
        System.out.println("PASS: hub layout, "+checks+" grid and label width cases");
    }
}
