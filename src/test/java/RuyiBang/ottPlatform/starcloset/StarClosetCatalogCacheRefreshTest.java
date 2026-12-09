package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StarClosetCatalogCacheRefreshTest {
    private static final String HOOK="https://api.render.com/deploy/srv-dcac21uk1f9s739flmmg?key=example_test_only";
    @Test void acceptsOnlyTheConfiguredStaticSiteHook(){
        assertNotNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(null));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(""));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK.replace("https:","http:")));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK.replace("api.render.com","example.com")));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK.replace("srv-dcac21uk1f9s739flmmg","srv-daj27q15efls73favagg")));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK+"&ref=main"));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK+"#secret"));
        assertNull(StarClosetCatalogCacheRefresh.validatedHook(HOOK.replace("api.render.com","user@api.render.com")));
    }
}
