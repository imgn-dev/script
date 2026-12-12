package be.imgn.script.internal.save.evolution;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/// The indefinite article messages put before a type or class name ([TypeMatcher#withArticle(String)]).
class TypeNameArticleTest {

    @Test
    void anComesBeforeANameReadWithAVowelSound() {
        assertThat(TypeMatcher.withArticle("i32")).isEqualTo("an i32");
        assertThat(TypeMatcher.withArticle("f32")).isEqualTo("an f32");
        assertThat(TypeMatcher.withArticle("Item")).isEqualTo("an Item");
        assertThat(TypeMatcher.withArticle("Ogre?")).isEqualTo("an Ogre?");
        assertThat(TypeMatcher.withArticle("org.example.Monster")).isEqualTo("an org.example.Monster");
        assertThat(TypeMatcher.withArticle("e")).isEqualTo("an e");
    }

    @Test
    void aComesBeforeEveryOtherName() {
        assertThat(TypeMatcher.withArticle("u8")).isEqualTo("a u8");
        assertThat(TypeMatcher.withArticle("string")).isEqualTo("a string");
        assertThat(TypeMatcher.withArticle("bool")).isEqualTo("a bool");
        assertThat(TypeMatcher.withArticle("Monster")).isEqualTo("a Monster");
        assertThat(TypeMatcher.withArticle("java.lang.String")).isEqualTo("a java.lang.String");
        assertThat(TypeMatcher.withArticle("f")).isEqualTo("a f");
        assertThat(TypeMatcher.withArticle("fx")).isEqualTo("a fx");
    }
}
