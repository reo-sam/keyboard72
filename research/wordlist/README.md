# The English word list (from 72.0.7 on)

`app/src/main/assets/english.nbipack` holds the words the keyboard knows before it learns any. The original dates from
January 2015: 77,047 words, about 72,000 of them with almost the same rating, so a rare word competed on equal terms
with a common one, and 5,065 word chains.

`words.tsv.gz` (word as written, rating, `new` where the 2015 list lacks it) and `pairs.tsv.gz` (words, value from -1 to
1) hold what the pack has now, in plain form:

- **Ratings:** every word is rated by its rank in wordfreq: 1.0 for the first, 0.9 at 100, 0.79 at 1,000, 0.72 at 3,000,
  0.63 at 10,000, 0.55 at 30,000, 0.47 at 100,000. Single letters, short additions and forms such as "cant" and "ill"
  are held lower, because they stood in the way of the word meant.
- **3,394 new words:** seen at least 2.6 times in a hundred million words, if SCOWL or GeoNames has them, and about 6
  times otherwise, without misspellings and slurs.
- **191,298 pairs:** how much more or less often than chance two words stand together. At most 200 for each first word,
  because the engine reads them all at every word. A pair moves a guess by 10% at most. The old chains stay.

Learned words and ratings the user gave are kept in other files and go on top of these.

The engine builds its search tree from the pack once. When the list changes, change `assets/wordlist-version.txt` too:
`WordList.kt` then has the tree built again at the first start.

## Sources

| What | From | Terms |
|---|---|---|
| Ratings, new words | [wordfreq](https://github.com/rspeer/wordfreq) 3.1.1 by Robyn Speer, with data from Google Books Ngrams, the Leeds Internet Corpus, Wikipedia, ParaCrawl, [OpenSubtitles](http://www.opensubtitles.org/) through OPUS, Twitter, and the SUBTLEX lists by Marc Brysbaert and others, which are [freely available](http://crr.ugent.be/programs-data/subtitle-frequencies) | CC BY-SA 4.0 |
| Pairs | [Tatoeba](https://tatoeba.org)'s sentences, as counted by [Kinetica](https://github.com/EZ-eta/kinetica) | CC BY 2.0 FR |
| Pairs | [Google Books Ngram Viewer](http://books.google.com/ngrams) data, as counted for [SymSpell](https://github.com/wolfgarbe/SymSpell) and packed in symspellpy | CC BY 3.0; MIT |
| Pairs with it's, you're, can't and the like | ratios counted in the Brown, web text, movie review, product review, NPS chat and Twitter samples of [NLTK](https://www.nltk.org/nltk_data/); no text from them is here | |
| Check that a word is a word | SCOWL by Kevin Atkinson, notice below | |
| Check that a name is a place | [GeoNames](https://www.geonames.org) through geonamescache | CC BY 4.0 |

The two files here and the ratings, new words and pairs in the pack are adapted from these and can be used under
[CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). That does not cover the engine or the original list:
see `LICENSE.md`.

> Copyright 2000-2011 by Kevin Atkinson. Permission to use, copy, modify, distribute and sell these word lists, the
> associated scripts, the output created from the scripts, and its documentation for any purpose is hereby granted
> without fee, provided that the above copyright notice appears in all copies and that both that copyright notice and
> this permission notice appear in supporting documentation. Kevin Atkinson makes no representations about the
> suitability of this array for any purpose. It is provided "as is" without express or implied warranty.
