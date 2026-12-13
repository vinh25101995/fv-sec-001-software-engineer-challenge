# PROMPTS.md

Tool: Claude Code (CLI), model Claude Opus 5.5.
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

## Claude app (claude.ai), model Claude Opus 5.5

After that, I used the Claude app to review the project on GitHub.

### App prompt 1

```
Đọc yêu cầu README.MD: 
Kiểm tra lại solution: https://github.com/vinh25101995/fv-sec-001-software-engineer-challenge
```
After this prompt, Claude found issues in the Markdown files and batch scripts, but did not review the scalability or maintainability of the code.

### App prompt 2

```
Đánh giá khả năng mở rộng và tính bảo trì
```

Then I went back to Claude Code to fix the issues found in the review.

## Claude Code (CLI), continued

I fixed the code issues first, and the other files after that.

## Prompt 17 (followed by the review from the Claude app session above, pasted as-is)

```
Fix this review


Bộ nhớ tăng theo số campaign × số luồng, và dữ liệu bị chép nhiều lần. Đường đi của dữ liệu là: mỗi luồng có một CampaignTable riêng → toMap() tạo String và HashMap mới cho mỗi luồng → gộp vào một HashMap chung → tạo List<CampaignTotals> → sort toàn bộ danh sách theo id. Bước sort này vừa không cần thiết vì đã có TopK, vừa trái với tinh thần "không sort". Lần thử với 1 triệu campaign bị OutOfMemory ngay cả với heap 256 MB.

Cách sửa:

gộp các bảng trực tiếp theo byte, không qua String
bỏ bước sort
hoặc chia campaign theo hash: mỗi luồng chỉ giữ một phần campaign
Cấu trúc file nằm cứng ở nhiều chỗ:
chuỗi EXPECTED_HEADER
FIELD_COUNT = 6
vị trí cột viết thẳng (commas[1], commas[3]…)
các field cố định trong CampaignStats
TOP_N và tên file kết quả trong Main

Thêm một cột hoặc đổi thứ tự cột phải sửa ở 4–5 nơi. Gom theo (campaign, ngày) thì phải đổi cả key của bảng băm.

FileChannel đọc theo vị trí, nên đầu vào phải là file đọc nhảy cóc được (seekable). Không đọc được từ pipe, stdin, file gzip hay stream từ S3. Muốn hỗ trợ thì cần thêm một chế độ chạy một luồng cho nguồn tuần tự.

Tính bảo trì

Điểm mạnh

Các tầng tách bạch rõ ràng: CLI → điều phối → chia khúc → đọc → parse → cộng dồn → xếp hạng → ghi file. Mỗi class làm một việc.
Kết quả không bị sửa sau khi tạo (dùng record), thông báo lỗi rõ ràng, exit code có tài liệu.
Tài liệu giải thích "tại sao": SOLUTION.md ghi các giả định, CLAUDE.md có mục "Rules that are easy to break", Javadoc giải thích lý do.
Test canh các bất biến quan trọng:
kết quả giống nhau với mọi số luồng
không tạo object mỗi dòng
ranh giới khúc đúng
so ngẫu nhiên với bản cài đặt tham chiếu
Không dùng thư viện ngoài.

Điểm yếu

RowParser được viết để chạy nhanh, nên khó sửa. Các vòng lặp bị gộp, ngày được kiểm tra bằng code thẳng, hash tính ngay lúc kiểm tra. Một thay đổi nhỏ có thể làm chậm đi gấp đôi mà không test nào báo, vì chỉ có test về việc tạo object, không có test về tốc độ. Kiến thức về cách code này hoạt động chỉ nằm trong comment và CLAUDE.md.
Hàm phụ phải nhận nhiều tham số chỉ để in thông báo lỗi. Gần như hàm nào cũng nhận (bytes, lineStart, lineEnd, offset). Có thể đưa các giá trị này thành field của parser (mỗi luồng một parser nên an toàn).
Code bị lặp: parseRow và parseLastRow cùng tự quét dấu phẩy.
Lỗi bất ngờ chưa được xử lý gọn. Main chỉ bắt MalformedRowException, ArithmeticException và IOException. Lỗi khác trong luồng con (ví dụ OutOfMemory) bị bọc trong IllegalStateException, rồi in stack trace và thoát với exit 1. Exit 1 lại đang được tài liệu ghi là "sai tham số", nên không đúng với bảng exit code.
Báo dòng lỗi không cố định. Khi có nhiều dòng lỗi ở các khúc khác nhau, dòng nào được báo phụ thuộc luồng nào chạy tới trước.
Mức truy cập class không thống nhất. TopK, Rankings, CampaignTotals là public, phần còn lại là package-private.
Số liệu benchmark trong README và SOLUTION.md gắn với một máy cụ thể, nên sẽ cũ ngay khi code thay đổi.
```

## Prompt 18 (reply to Claude asking whether to commit the review fixes, re-run the benchmark and push)

```
OK
```

## Prompt 19

```
Run docker test.
```

## Prompt 20 (reply to Claude offering to fix the stale Docker timings and Dockerfile comment, then commit and push)

```
Ok
```

## Prompt 21
Fixing the issues in the Markdown files and batch scripts:
```
README.MD: phần Setup vẫn là unzip ad_data.csv.zip, mà repo không có file zip -> Giải thích cách lấy file từ repo gốc
Thêm các lưu ý trong trường hợp người sử dụng dùng macos/linux trong batch
```

## Prompt 22 (typed answer to Claude asking for the URL of the original repository; Claude’s other question, what to add for macOS/Linux, was answered by picking its option "Notes + bash script")

```
https://github.com/flinters-vietnam/recruitment/tree/main/fv-sec-001-software-engineer-challenge.
Add this source repo for people know
```

## Prompt 23

```
Bổ sung các promts.md
Các promt thay đổi là t bổ sung phần review bằng công cụ ngoài
```
