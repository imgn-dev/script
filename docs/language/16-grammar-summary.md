## 16. Grammar summary

Draft grammar for the whole language (ISO EBNF). Milestones refine it; the parser is hand-written recursive descent
with precedence climbing for binary operators.

```
module-body        = { import-declaration } , { top-level-item } ;
snippet            = { statement } , [ expression ] ;
top-level-item     = function-declaration | struct-declaration | enum-declaration | variable-declaration
                   | constant-declaration | handler-declaration | coroutine-declaration | statement ;
handler-declaration   = "on" , identifier , "(" , identifier , ")" , block ;
coroutine-declaration = [ export-modifier ] , "coroutine" , "fn" , identifier , "(" , [ parameters ] , ")" , block ;
(function, struct, enum and variable declarations may start with an export-modifier at top level)

type               = named-type , [ "?" ]
                   | "fn" , "(" , [ type , { "," , type } ] , ")" , [ "->" , type ] ;
named-type         = identifier , [ "<" , type , { "," , type } , ">" ] ;
path               = identifier , { "." , identifier } ;

statement          = variable-declaration | constant-declaration | assignment | expression-statement | if-statement
                   | while-statement | for-statement | break-statement | continue-statement
                   | return-statement | wait-statement | block ;
assignment         = place , assignment-operator , expression , ";" ;
place              = identifier , { "." , identifier | "[" , expression , "]" } ;
assignment-operator = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" ;
expression-statement = expression , ";" ;
if-statement       = "if" , condition , block , [ "else" , ( if-statement | block ) ] ;
condition          = head-expression | "let" , pattern , "=" , head-expression ;
while-statement    = "while" , head-expression , block ;
for-statement      = "for" , [ "var" ] , identifier , [ "," , identifier ] , "in" , head-expression , block ;
wait-statement     = "wait" , ( expression | "until" , expression | "next" ) , ";" ;

expression         = or-expression ;
head-expression    = expression ;                (with the construction restriction below)
or-expression      = and-expression , { "||" , and-expression } ;
and-expression     = equality , { "&&" , equality } ;
equality           = comparison , [ ( "==" | "!=" ) , comparison ] ;
comparison         = range , [ ( "<" | "<=" | ">" | ">=" ) , range ] ;
range              = bit-or , [ ( ".." | "..=" ) , bit-or ] ;
bit-or             = bit-xor , { "|" , bit-xor } ;
bit-xor            = bit-and , { "^" , bit-and } ;
bit-and            = shift , { "&" , shift } ;
shift              = additive , { ( "<<" | ">>" | ">>>" ) , additive } ;
additive           = multiplicative , { ( "+" | "-" ) , multiplicative } ;
multiplicative     = unary , { ( "*" | "/" | "%" ) , unary } ;
unary              = ( "-" | "!" | "~" ) , unary | postfix ;
postfix            = primary , { "." , identifier | "(" , [ arguments ] , ")" | "[" , expression , "]" } ;
primary            = literal | "null" | identifier | "(" , expression , ")" | block | if-expression
                   | match-expression | lambda | list-literal | map-literal | construction
                   | "new" , named-type , "(" , [ arguments ] , ")" | "start" , postfix ;
if-expression      = "if" , condition , block , "else" , ( if-expression | block ) ;
construction       = path , "{" , [ field-initialiser , { "," , field-initialiser } , [ "," ] ] , "}" ;
field-initialiser  = identifier , ":" , expression | identifier ;      (shorthand: field = variable of that name)
list-literal       = "[" , [ expression , { "," , expression } , [ "," ] ] , "]" ;
map-literal        = "[" , ":" , "]" | "[" , expression , ":" , expression ,
                     { "," , expression , ":" , expression } , [ "," ] , "]" ;
arguments          = expression , { "," , expression } , [ "," ] ;

pattern            = alternative-pattern ;
alternative-pattern = single-pattern , { "|" , single-pattern } ;
single-pattern     = "_" | identifier | literal-pattern | range-pattern | "null"
                   | path                                               (enum variant, Java enum constant, `None`)
                   | path , "(" , pattern , { "," , pattern } , ")"      (positional variant)
                   | path , "{" , [ field-pattern , { "," , field-pattern } ] , [ "," , ".." | ".." ] , "}"
                   | named-type , identifier ;                          (Java type pattern)
field-pattern      = identifier , [ ":" , pattern ] ;
literal-pattern    = [ "-" ] , ( integer-literal | float-literal ) | bool-literal | string-literal | "f32" , "." , "nan" ;
range-pattern      = literal-pattern , ( ".." | "..=" ) , literal-pattern ;
match-expression   = "match" , head-expression , "{" , arm , { "," , arm } , [ "," ] , "}" ;
arm                = pattern , [ "if" , expression ] , "=>" , ( expression | block ) ;
```

`wait until` and `wait next` use contextual words (`until`, `next` are not reserved). **Construction restriction:** in
a `head-expression` (the condition of `if` and `while`, the collection of `for`, the scrutinee of `match`), a
construction `Name { ... }` is not allowed anywhere outside parentheses, brackets or a call's argument list, so that
`while i < n { ... }` and `if flag { ... }` are unambiguous; write `if (point == Point { x: 0.0, y: 0.0 }) { ... }`.
For the same reason a block is not allowed in a `head-expression` outside parentheses, a call's argument list, an
interpolation or another block: write `if ({ ... }) { ... }`.

### 16.1 Implemented subset

Milestones 0 to 3 implement this subset:

```
module-body          = { top-level-item } ;
snippet              = { statement } , [ expression ] ;
top-level-item       = function-declaration | statement ;      (a top-level let or var declares a module variable)
function-declaration = [ "export" ] , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
parameters           = parameter , { "," , parameter } , [ "," ] ;
parameter            = identifier , ":" , type ;
type                 = identifier , [ "?" ] ;                  (a built-in type or a declared Java class; "?" M3)

statement            = constant-declaration | variable-declaration | assignment | if-statement
                     | while-statement | for-statement | "break" , ";" | "continue" , ";"
                     | "return" , [ expression ] , ";" | block | expression , ";" ;
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , expression , ";" ;
variable-declaration = ( "let" | "var" ) , identifier , [ ":" , type ] , "=" , expression , ";" ;
assignment           = path , assignment-operator , expression , ";" ;
path                 = identifier , { "." , identifier } ;
assignment-operator  = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" ;
if-statement         = "if" , condition , block , [ "else" , ( if-statement | block ) ] ;
condition            = head-expression | "let" , pattern , "=" , head-expression ;          ("let": M3)
pattern              = "_" | identifier | ( "Ok" | "Err" ) , "(" , ( "_" | identifier ) , ")" ;     (M3)
while-statement      = "while" , head-expression , block ;
for-statement        = "for" , identifier , "in" , head-expression , block ;     (its head-expression is a range)
block                = "{" , { statement } , [ expression ] , "}" ;

expression           = or-expression ;
head-expression      = expression ;                (no block outside parentheses, arguments, interpolations, blocks)
or-expression        = and-expression , { "||" , and-expression } ;
and-expression       = equality , { "&&" , equality } ;
equality             = comparison , [ ( "==" | "!=" ) , comparison ] ;
comparison           = range , [ ( "<" | "<=" | ">" | ">=" ) , range ] ;
range                = bit-or , [ ( ".." | "..=" ) , bit-or ] ;              (only as the range of a for)
bit-or               = bit-xor , { "|" , bit-xor } ;
bit-xor              = bit-and , { "^" , bit-and } ;
bit-and              = shift , { "&" , shift } ;
shift                = additive , { ( "<<" | ">>" | ">>>" ) , additive } ;
additive             = multiplicative , { ( "+" | "-" ) , multiplicative } ;
multiplicative       = unary , { ( "*" | "/" | "%" ) , unary } ;
unary                = ( "-" | "!" | "~" ) , unary | postfix ;
postfix              = primary , { "." , identifier | "(" , [ arguments ] , ")" } ;
primary              = integer-literal | float-literal | bool-literal | string-literal
                     | "null" | identifier | "(" , expression , ")" | block | if-expression
                     | "new" , identifier , "(" , [ arguments ] , ")" ;              ("null", "new": M3)
if-expression        = "if" , condition , block , "else" , ( if-expression | block ) ;
arguments            = expression , { "," , expression } , [ "," ] ;
```

A statement that starts with `{` or `if` is a block or `if` statement, never the start of an expression statement;
when it ends its enclosing block without a `;`, it is that block's trailing expression (6.6), as is an expression
before the closing `}` without a `;`. `fn` inside a block or a snippet and `export` before anything but `fn` are
errors. A string literal may contain interpolations (3.3). Comments, all literal forms, every operator of 6.1 except
`[]`, and the statements of section 7 work as described above, with the restrictions stated there for M1 to M3. The
path of an assignment may end with fields of Java objects (7), and the patterns of `if let` are those of 8.4.
