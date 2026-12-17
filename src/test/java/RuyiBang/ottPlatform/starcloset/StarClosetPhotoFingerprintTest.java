package RuyiBang.ottPlatform.starcloset;

import org.junit.jupiter.api.Test;

class StarClosetPhotoFingerprintTest {
    private final StarClosetPhotoFingerprintFixtures fixtures=new StarClosetPhotoFingerprintFixtures();
    @Test void reusableReferencePreservesEveryMatchResult(){fixtures.reusableReferencePreservesEveryMatchResult();}
    @Test void identicalBytesAreExact(){fixtures.identicalBytesAreExact();}
    @Test void resizedOrReencodedPhotographsAreOnlyPossibleMatches() throws Exception {fixtures.resizedOrReencodedPhotographsAreOnlyPossibleMatches();}
    @Test void differentColorsOrAspectRatiosDoNotMatch(){fixtures.differentColorsOrAspectRatiosDoNotMatch();}
    @Test void uniformImagesAreNotFlaggedByPerceptualHash(){fixtures.uniformImagesAreNotFlaggedByPerceptualHash();}
}
