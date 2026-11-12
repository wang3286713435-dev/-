package com.zhuoyu.delivery.datasteward.nas.initialization;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;

/** Bounded structural evidence only: never messages, SQL text, paths or throwable rendering. */
final class NasIntakeFailureDiagnostic {
    static final int MAX_CAUSES=8;
    static final int MAX_CLASS_LENGTH=160;
    private NasIntakeFailureDiagnostic() {}

    static Summary summarize(Throwable failure) {
        var classes=new ArrayList<String>();
        var sql=new ArrayList<SqlEvidence>();
        var seen=Collections.newSetFromMap(new IdentityHashMap<Throwable,Boolean>());
        Throwable current=failure;
        boolean cycle=false;
        boolean inaccessible=false;
        try {
            while(current!=null && classes.size()<MAX_CAUSES) {
                if(!seen.add(current)){cycle=true;break;}
                String name=current.getClass().getName();
                classes.add(name.length()>MAX_CLASS_LENGTH?name.substring(0,MAX_CLASS_LENGTH):name);
                if(current instanceof SQLException database) {
                    String state=database.getSQLState();
                    sql.add(new SqlEvidence(classes.size()-1,
                        state==null?"UNKNOWN":state.matches("[A-Z0-9]{5}")?state:"INVALID",database.getErrorCode()));
                }
                current=current.getCause();
            }
            if(current!=null && seen.contains(current))cycle=true;
        } catch(RuntimeException unavailable) {
            // Diagnostics must not replace the original failure if an exception accessor is broken.
            inaccessible=true;
        }
        return new Summary(List.copyOf(classes),List.copyOf(sql),cycle,
            !cycle && current!=null && classes.size()==MAX_CAUSES,inaccessible);
    }

    record SqlEvidence(int causeIndex,String sqlState,int vendorCode) {}
    record Summary(List<String> exceptionClasses,List<SqlEvidence> sql,boolean cycle,
        boolean truncated,boolean inaccessible) {}
}
