# PROMPTS.md

Tool: Claude Code (CLI), model Claude Opus 5.5.
The prompts below are pasted as-is, in the order they were sent, without edits.

## Prompt 1

```
/init
```

## Prompt 2

```
Viết chương trình xử lý với java(21)
```

## Prompt 3 (feedback when rejecting the first implementation plan)

```
Approach:
 1. spend into long cents, exactly, accepting 0–2 decimals -> I think we should using 6 decimal and write it in solution.md
 2. Malformed rows should throw an exception beacause it can make wrong answer
 3.Ranking: Using priorityQueue or custom heap
 4. All assumptions regarding the input and output must be documented in the output file.

Files to create: The ranking tests should also be included.
```

## Prompt 4

```
Kiểm tra và chạy thử lại docker.
Export PROMPTS.md
```

## Prompt 5

```
Kiểm tra heap memory, kiểm tra object nào đang chiếm nhiều memory nhất
```

## Prompt 6

```
Trong benchmark result thấy đang peak lên tới 91MB. kiểm tra lại
```

## Prompt 7

```
Ok, apply shink buffer from 1MB to 128KB and Recommend -Xmx16m in the README and Dockerfile instead of putting it in code.
```

## Prompt 8 (Claude Code's built-in code review command)

```
/code-review
```

## Prompt 9 (reply to the code review findings)

```
Fixing it
```

## Prompt 10

```
Tìm kiếm các lỗi hiệu năng ảnh hưởng tới việc xử lý RAM và CPU trong code base hiện tại
```

## Prompt 11 (A = rewrite the row parser, B = recommend -XX:+UseSerialGC; both proposed in the answer to Prompt 10)

```
OK, apply A and B
```

## Prompt 12

```
Adding promt.md
```

## Prompt 13

```
tìm các lỗi xử lý số, đặc biệt kiểm tra các phép chia hay xử lý số thập phân có thể gây ra ảnh hưởng
```

## Prompt 14 (Claude Code plugin skill: test strategy)

```
/engineering:testing-strategy
```

## Prompt 15

```
Bổ sung các testcase còn thiếu
```

## Prompt 16

```
Export promt. And commit to https://github.com/vinh25101995/fv-sec-001-software-engineer-challenge.git
```
