Setext heading level one
========================

Setext heading level two
------------------------

# ATX heading with closing hashes ##

<div class="note">
  <p>An <b>HTML</b> block, kept as it is.</p>
</div>

Inline <span style="color:red">HTML</span> and an entity &amp; a numeric one &#169;.

Double underscores __are bold in CommonMark__ and stay exactly as typed.
Equals signs ==highlight== are not Markdown here and must stay.
A footnote reference[^1] and an inline one^[like this].

[^1]: The footnote text.

A [reference link][ref] and a [collapsed one][] and a [shortcut].

[ref]: https://example.com/ref "Title"
[collapsed one]: https://example.com/c
[shortcut]: <https://example.com/s>

Line with two trailing spaces for a hard break  
next line after the hard break, and a backslash break\
and the line after it.

	A line starting with a tab (indented code).
Text	with	tabs	inside.

Emoji: 👍🏽 family 👨‍👩‍👧 flag 🇫🇷 and **bold 😀 emoji**.
Right-to-left: مرحبا بالعالم and שלום **עולם** mixed.
Escapes: \*not italic\*, \# not a heading, \[not a link\], a \| pipe.
Autolink <https://example.com/auto> and a bare URL https://example.com/bare.

* star bullet
+ plus bullet
    - nested dash bullet, four spaces
1) ordered with a parenthesis
- [X] capital X task
- [ ]	tab after the checkbox

```kotlin
val text = "**not bold in code**"
```

~~~
tilde fence with # not a heading
~~~

***

| Left | Center | Right |
|:-----|:------:|------:|
| a \| escaped pipe | `code` | **b** |

> Quote line one
lazy continuation line
> > nested quote

Windows line endings start here:
# CRLF heading
Some **bold** and _italic_ with CRLF.
- [ ] CRLF task

A lone carriage returnin the middle of a line.
No final newline after this **last** line.