import dev.androidagent.probe.*;
import org.json.*;

public class WidgetTableTest {
    static void check(boolean condition,String message){if(!condition)throw new AssertionError(message);}
    static JSONArray project(String markdown)throws Exception{
        return WidgetMessages.project(new JSONArray().put(new JSONObject().put("id","table-message").put("type","agentMessage").put("text",markdown)));
    }
    public static void main(String[] args)throws Exception{
        check(WidgetTable.columnGroups(3,360,1).length==1,"ordinary three-column table stays together");
        check(WidgetTable.columnGroups(3,200,1).length==2,"narrow table uses bands");
        check(WidgetTable.columnGroups(3,360,2).length==2,"large font keeps readable two-column bands");
        check(WidgetTable.columnGroups(0,200,1).length==0,"empty table");
        for(int columns=1;columns<=16;columns++)for(int width:new int[]{180,200,280,360,480,720})for(float scale:new float[]{1,1.3f,2,3}){
            int[][] bands=WidgetTable.columnGroups(columns,width,scale);
            int[] appearances=new int[columns];int next=1,total=0;
            for(int[] band:bands){
                check(band[0]==0,"row key is repeated");
                for(int c:band){check(c>=0&&c<columns,"valid column");appearances[c]++;total++;if(c>0)check(c==next++,"column order retained");}
            }
            check(appearances[0]==bands.length,"anchor in every band");
            for(int c=1;c<columns;c++)check(appearances[c]==1,"every non-anchor cell exactly once");
            check(total<=WidgetTable.expandedCells(columns),"display budget includes duplicated keys");
        }
        // Previously >60 characters switched the whole table to text, and >1000
        // characters or >8 columns discarded structured cell metadata entirely.
        String longCell=new String(new char[2200]).replace('\0','한')+"😀끝";
        JSONArray rows=project("| 항목 | 설명 |\n|:--|--:|\n| **긴 셀** | "+longCell+" |\n| 빈 셀 | |\n");
        check(rows.length()==2,"long row grouped without flattening");
        JSONObject first=rows.getJSONObject(0);JSONArray cells=first.getJSONArray("tableRows");
        check(cells.getJSONArray(1).getJSONObject(1).getString("text").equals(longCell),"long cell preserved including surrogate pair");
        check(cells.getJSONArray(1).getJSONObject(0).getJSONArray("spans").length()==1,"inline style preserved");
        check(cells.getJSONArray(1).getJSONObject(1).getString("align").equals("RIGHT"),"alignment preserved");
        check(rows.getJSONObject(1).getInt("rowStart")==2,"continued row identity");
        check(rows.getJSONObject(1).getJSONArray("tableRows").getJSONArray(1).getJSONObject(1).getString("text").isEmpty(),"empty cell stays a cell");
        String header="|a|b|c|d|e|f|g|h|i|\n|--|--|--|--|--|--|--|--|--|\n";
        rows=project(header+"|1|2|3|4|5|6|7|8|9|\n");
        check(rows.length()==1&&rows.getJSONObject(0).getJSONArray("tableRows").getJSONArray(1).length()==9,"wide table retains all cells");
        rows=project("|a|b|\n|--|--|\n");
        check(rows.length()==1&&rows.getJSONObject(0).getJSONArray("tableRows").length()==1,"header-only table remains visible");
        StringBuilder huge=new StringBuilder(header);for(int i=0;i<150;i++)huge.append("|**key**|2|3|4|5|6|7|8|9|\n");
        rows=project(huge.toString());int expanded=0;
        check(rows.getJSONObject(0).getString("role").equals("표시 범위"),"oversized table has explicit omission notice");
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.getJSONObject(i);if(!row.optString("kind").equals("table"))continue;
            check(row.getString("message").equals("table-message")&&row.getInt("block")==0,"detail ownership metadata");
            JSONArray table=row.getJSONArray("tableRows");
            for(int r=0;r<table.length();r++)expanded+=WidgetTable.expandedCells(table.getJSONArray(r).length());
        }
        check(expanded>0&&expanded<=240,"expanded cell budget");
        System.out.println("PASS widget tables: narrow/large-font column bands, no lost columns, long/empty/styled cells, continued headers, source identity, expanded payload budget");
    }
}
