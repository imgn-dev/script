## 16. Grammar summary

The grammar of the whole language in outline (ISO EBNF); 16.1 gives it as the parser implements it. The
parser is hand-written recursive descent with precedence climbing for binary operators.

```
module-body        = { import-declaration } , { top-level-item } ;
snippet            = { statement } , [ expression ] ;
top-level-item     = [ export-modifier ] , ( function-declaration | struct-declaration | enum-declaration
                                           | variable-declaration | constant-declaration | coroutine-declaration )
                   | event-handler | statement ;
import-declaration = "import" , module-path , [ "as" , identifier ] , ";"
                   | "from" , module-path , "import" , identifier , { "," , identifier } , ";" ;
module-path        = identifier , { "." , identifier } ;                 (a module's whole name: "monsters.skeleton")
export-modifier    = "export" , [ "global" ] ;
event-handler      = "on" , path , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" , block ;
coroutine-declaration = "coroutine" , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;

struct-declaration = "struct" , identifier , "{" , field , { "," , field } , [ "," ] ,
                     { method | operator-definition } , "}" ;
field              = identifier , ":" , type , [ "=" , expression ] ;      (a constant expression, 5.2)
enum-declaration   = "enum" , identifier , "{" , variant , { "," , variant } , [ "," ] ,
                     { method | operator-definition } , "}" ;
variant            = identifier , [ "{" , variant-field , { "," , variant-field } , [ "," ] , "}"
                                  | "(" , type , { "," , type } , [ "," ] , ")" ] ;
variant-field      = identifier , ":" , type ;
method             = "fn" , identifier , "(" , "self" , { "," , parameter } , ")" , [ "->" , type ] , block ;
operator-definition = "operator" , ( "+" | "-" | "*" | "/" | "%" | "<" ) , "(" , operator-parameter ,
                      [ "," , operator-parameter ] , ")" , "->" , type , block ;
operator-parameter = "self" | parameter ;

type               = named-type , [ "?" ]
                   | "(" , ")"                                          (only as a type argument)
                   | "fn" , "(" , [ type , { "," , type } ] , ")" , [ "->" , type ] ;
named-type         = identifier , [ "." , identifier ] , [ "<" , type , { "," , type } , ">" ] ;
                                                                        (a type of an imported module: "combat.Damage")
path               = identifier , { "." , identifier } ;

statement          = variable-declaration | constant-declaration | discard-statement | assignment
                   | expression-statement | if-statement | match-expression | while-statement | for-statement
                   | break-statement | continue-statement | return-statement | wait-statement | block ;
discard-statement  = "let" , "_" , "=" , expression , ";" ;
assignment         = place , assignment-operator , expression , ";" ;
place              = identifier , { "." , identifier | "[" , expression , "]" } ;
assignment-operator = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" ;
expression-statement = expression , ";" ;
if-statement       = "if" , condition , block , [ "else" , ( if-statement | block ) ] ;
condition          = head-expression | "let" , pattern , "=" , head-expression ;
while-statement    = "while" , head-expression , block ;
for-statement      = "for" , for-variables , "in" , head-expression , block ;
for-variables      = [ "var" ] , loop-name | loop-name , "," , [ "var" ] , loop-name ;
loop-name          = identifier | "_" ;
wait-statement     = "wait" , ( expression , [ "ticks" | "tick" ] | "until" , expression | "next" ) , ";" ;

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
lambda             = "fn" , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" ,
                     [ "->" , type ] , ( "=>" , expression | block ) ;
lambda-parameter   = identifier , [ ":" , type ] ;

pattern            = single-pattern , { "|" , single-pattern } ;
single-pattern     = "_" | identifier | "null" | literal-pattern | range-pattern
                   | path                                               (a variant, a Java enum constant)
                   | path , "(" , [ pattern , { "," , pattern } , [ "," ] ] , ")"
                   | path , "{" , [ field-patterns ] , "}"
                   | identifier , ( identifier | "_" ) ;                 (a type pattern)
field-patterns     = ".." | field-pattern , [ "," , [ field-patterns ] ] ;
field-pattern      = identifier , [ ":" , pattern ] ;
literal-pattern    = [ "-" ] , ( integer-literal | i64-literal | float-literal | numeric-constant ) | bool-literal
                   | string-literal ;                                   (without interpolations)
numeric-constant   = ( "i32" | "i64" | "f32" ) , "." , identifier ;
range-pattern      = literal-pattern , ( ".." | "..=" ) , literal-pattern ;
match-expression   = "match" , head-expression , "{" , [ arm , { arm-separator , arm } , [ "," ] ] , "}" ;
arm                = pattern , [ "if" , expression ] , "=>" , ( block | expression ) ;
arm-separator      = "," | (nothing, after an arm whose body is a block) ;
```

`wait until`, `wait next` and `wait n ticks` use contextual words (`until`, `next`, `ticks` and `tick` are not
reserved). A `match` that starts a statement is a statement, like a block or an `if`, and needs no `;`;
an arm whose body is a block ends at its `}`. **Construction restriction:** in a `head-expression` (the condition
of `if` and `while`, the collection of `for`, the scrutinee of `match`), a construction `Name { ... }` is not allowed anywhere outside parentheses, brackets or a call's argument list,
so that `while i < n { ... }` and `if flag { ... }` are unambiguous; write `if (point == Point { x: 0.0, y: 0.0 }) { ...
}`. A construction written there without parentheses, whose first field (`Name { x: ...` or `Name { x, ...`) shows it
cannot be the body, is error E0115. For the same reason a block is not allowed in a `head-expression` outside
parentheses, a call's argument list, an interpolation or another block: write `if ({ ... }) { ... }`.

### 16.1 Implemented grammar

Milestones 0 to 10 implement this grammar; the notes in parentheses give the milestone that brought a form, and its
restrictions:

```
module-body          = { import-declaration } , { top-level-item } ;                                   (imports: M6)
snippet              = { statement } , [ expression ] ;
top-level-item       = [ export-modifier ] , ( function-declaration | struct-declaration | enum-declaration
                                             | constant-declaration | variable-declaration
                                             | coroutine-declaration )
                     | event-handler | statement ;
                                                   (a top-level let or var declares a module variable; an
                                                    export-modifier before anything but fn: M6; event-handler: M6;
                                                    coroutine-declaration: M10, without "export global")
import-declaration   = "import" , module-path , [ "as" , identifier ] , ";"
                     | "from" , module-path , "import" , identifier , { "," , identifier } , ";" ;         (M6)
module-path          = identifier , { "." , identifier } ;                      (more than one segment: after M10)
export-modifier      = "export" , [ "global" ] ;                                              ("global": M6)
event-handler        = "on" , path , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" ,
                       block ;                                                                         (M6)
path                 = identifier , { "." , identifier } ;
coroutine-declaration = "coroutine" , "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
                                                                                                               (M10)
function-declaration = "fn" , identifier , "(" , [ parameters ] , ")" , [ "->" , type ] , block ;
parameters           = parameter , { "," , parameter } , [ "," ] ;
parameter            = identifier , ":" , type ;
struct-declaration   = "struct" , identifier , "{" , field , { "," , field } , [ "," ] ,
                       { method | operator-definition } , "}" ;                                        (M4)
field                = identifier , ":" , type , [ "=" , expression ] ;
enum-declaration     = "enum" , identifier , "{" , variant , { "," , variant } , [ "," ] ,
                       { method | operator-definition } , "}" ;                                        (M4)
variant              = identifier , [ "{" , variant-field , { "," , variant-field } , [ "," ] , "}"
                                    | "(" , type , { "," , type } , [ "," ] , ")" ] ;
variant-field        = identifier , ":" , type ;
method               = "fn" , identifier , "(" , "self" , { "," , parameter } , ")" , [ "->" , type ] , block ;
operator-definition  = "operator" , ( "+" | "-" | "*" | "/" | "%" | "<" ) , "(" , operator-parameter ,
                       [ "," , operator-parameter ] , ")" , "->" , type , block ;
operator-parameter   = "self" | parameter ;
type                 = identifier , [ "." , identifier ] , [ "<" , type , { "," , type } , ">" ] , [ "?" ]
                     | "(" , ")" | "fn" , "(" , [ type , { "," , type } ] , ")" , [ "->" , type ] ;
                                                   ("?" M3; type arguments and "()" M4; Array, List, Map M5;
                                                    a module qualifier, function types and Subscription M6)

statement            = constant-declaration | variable-declaration | discard-statement | assignment
                     | if-statement | match-expression | while-statement | for-statement
                     | "break" , ";" | "continue" , ";" | "return" , [ expression ] , ";" | wait-statement
                     | block | expression , ";" ;
wait-statement       = "wait" , ( "next" | "until" , expression | expression , [ "ticks" | "tick" ] ) , ";" ;
                                                   (M10; only in a coroutine fn; "ticks" on a clock in ticks)
constant-declaration = "const" , identifier , [ ":" , type ] , "=" , expression , ";" ;
variable-declaration = ( "let" | "var" ) , identifier , [ ":" , type ] , "=" , expression , ";" ;
discard-statement    = "let" , "_" , "=" , expression , ";" ;                                         (M4)
assignment           = place , assignment-operator , expression , ";" ;
place                = identifier , { "." , identifier | "[" , expression , "]" } ;          ("[ ]": M5)
assignment-operator  = "=" | "+=" | "-=" | "*=" | "/=" | "%=" | "&=" | "|=" | "^=" | "<<=" | ">>=" | ">>>=" ;
if-statement         = "if" , condition , block , [ "else" , ( if-statement | block ) ] ;
condition            = head-expression | "let" , pattern , "=" , head-expression ;          ("let": M3)
while-statement      = "while" , head-expression , block ;
for-statement        = "for" , for-variables , "in" , head-expression , block ;
                                                   (a range: one variable, without "var"; collections: M5)
for-variables        = [ "var" ] , loop-name | loop-name , "," , [ "var" ] , loop-name ;
loop-name            = identifier | "_" ;
block                = "{" , { statement } , [ expression ] , "}" ;

expression           = or-expression ;
head-expression      = expression ;           (no construction or block outside parentheses, arguments, interpolations,
                                               blocks)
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
postfix              = primary , { "." , identifier | "(" , [ arguments ] , ")" | "{" , [ field-initialisers ] , "}"
                     | "[" , expression , "]" } ;
                                                   (the braces of a construction, after a path: M4; "[ ]": M5)
field-initialisers   = field-initialiser , { "," , field-initialiser } , [ "," ] ;
field-initialiser    = identifier , [ ":" , expression ] ;
primary              = integer-literal | i64-literal | float-literal | bool-literal | string-literal
                     | "null" | identifier | "(" , expression , ")" | block | if-expression
                     | match-expression | "new" , identifier , "(" , [ arguments ] , ")" | list-literal | map-literal
                     | lambda | "start" , postfix ;
                                                   ("null", "new": M3; match-expression: M4; literals: M5;
                                                    lambda: M6; start, whose postfix ends with a call: M10)
lambda               = "fn" , "(" , [ lambda-parameter , { "," , lambda-parameter } , [ "," ] ] , ")" ,
                       [ "->" , type ] , ( "=>" , expression | block ) ;                                (M6)
lambda-parameter     = identifier , [ ":" , type ] ;
list-literal         = "[" , [ expression , { "," , expression } , [ "," ] ] , "]" ;
map-literal          = "[" , ":" , "]" | "[" , expression , ":" , expression ,
                       { "," , expression , ":" , expression } , [ "," ] , "]" ;
if-expression        = "if" , condition , block , "else" , ( if-expression | block ) ;
arguments            = expression , { "," , expression } , [ "," ] ;

pattern              = single-pattern , { "|" , single-pattern } ;                                   (M4)
single-pattern       = "_" | identifier | "null" | literal-pattern | range-pattern | path
                     | path , "(" , [ pattern , { "," , pattern } , [ "," ] ] , ")"
                     | path , "{" , [ field-patterns ] , "}"
                     | identifier , ( identifier | "_" ) ;
field-patterns       = ".." | field-pattern , [ "," , [ field-patterns ] ] ;
field-pattern        = identifier , [ ":" , pattern ] ;
literal-pattern      = [ "-" ] , ( integer-literal | i64-literal | float-literal | numeric-constant ) | bool-literal
                     | string-literal ;
numeric-constant     = ( "i32" | "i64" | "f32" ) , "." , identifier ;
range-pattern        = literal-pattern , ( ".." | "..=" ) , literal-pattern ;
match-expression     = "match" , head-expression , "{" , [ arm , { arm-separator , arm } , [ "," ] ] , "}" ;
arm                  = pattern , [ "if" , expression ] , "=>" , ( block | expression ) ;
arm-separator        = "," | (nothing, after an arm whose body is a block) ;
```

A statement that starts with `{`, `if` or `match` is a block, `if` or `match` statement, never the start of an
expression statement; when it ends its enclosing block without a `;`, it is that block's trailing expression (6.6),
as is an expression before the closing `}` without a `;`. `fn` inside a block or a snippet, `struct` and `enum`
anywhere but at the top level of a module, `on` anywhere but at the top level of a module, `import` after another
item, and `export` before a statement, a handler or an import are errors. A statement that starts with `fn(` is an
expression statement (a lambda), and `fn` followed by a name in a block is a misplaced function declaration. In a type,
`fn` is a function type only before `(`. A string literal may
contain interpolations (3.3). Comments, all literal forms, every operator of 6.1, and the statements of section 7 work
as described above, with the restrictions stated there. The place of an assignment is a name followed by fields of
structs and of Java objects and by elements of collections (7).
