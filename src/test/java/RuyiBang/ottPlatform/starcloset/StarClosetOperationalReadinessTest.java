package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static RuyiBang.ottPlatform.starcloset.StarClosetOperationalReadinessController.check;

class StarClosetOperationalReadinessTest {
    @Test void missingRelationOrSchemaOrSelectNeverReportsReady(){
        assertFalse(check("candidate",false,true,true,true,true,false).ready());
        assertFalse(check("candidate",true,false,true,true,true,false).ready());
        assertFalse(check("candidate",true,true,false,true,true,false).ready());
    }
    @Test void readOnlySourcesDoNotRequireWrites(){
        assertTrue(check("candidate",true,true,true,false,false,false).ready());
    }
    @Test void ledgerRequiresBothInsertAndUpdate(){
        assertFalse(check("test_budget",true,true,true,false,true,true).ready());
        assertFalse(check("test_budget",true,true,true,true,false,true).ready());
        assertTrue(check("test_budget",true,true,true,true,true,true).ready());
    }
}
