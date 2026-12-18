# Citations & References（学术参考与致谢）

`hkrime` 的方言音系/词汇规范、多词典分层概率融合、整句统计解码、端侧神经精排与公开版语言模型训练均建立在以下学术研究与开源项目之上。谨向原作者与开源社区致谢。

---

## 一、客家方言与汉语音韵研究

1. **广西大学硕士学位论文《玉林市高峰镇客家方言研究》**  
   高峰客语音韵系统、同音字汇、词汇表与方言语法例句体系的核心实录来源；数字化字词库与历史音韵推导参考公开项目 [Yulin-gaofeng-hakka](https://github.com/hazukieq/Yulin-gaofeng-hakka)。
2. **《廣韻》（宋·陈彭年等）**  
   用于高峰客家话未收录汉字的中古音韵地位对齐与历史音韵推导补全。
3. **Ferguson, C. A. (1959).** *Diglossia*. *Word*, 15(2), 325–340.  
   双言制（Diglossic Continuum）语言学框架，指导方言与现代共同语双域混合重放训练及端侧神经底座切换设计。

---

## 二、输入法解码、词典融合与端侧神经精排

4. **Stone, M. (1961).** *The Opinion Pool*. *The Annals of Mathematical Statistics*, 32(4), 1339–1342.  
   线性意见池（Linear Opinion Pool）概率融合理论，用于 `[lexicon].sources` 多词典分层（`core` / `dialect` / `ext`）独立平滑归一化与 `mix` 加权混合。
5. **Chen, Z., & Lee, K.-F. (2000).** *A New Statistical Approach to Chinese Pinyin Input*. Proceedings of the 38th Annual Meeting of the Association for Computational Linguistics (ACL 2000), 241–247.  
   中文音码整句统计解码与词图 Viterbi / N-best Beam 搜索的经典理论基础。
6. **Heafield, K. (2011).** *KenLM: Faster and Smaller Language Model Queries*. Proceedings of the Sixth Workshop on Statistical Machine Translation (WMT 2011), 187–197.  
   端侧 4-gram 字符级语言模型（`hakka.klm`、`zh-hans.klm`）量化 Trie 构建与零复制 `mmap` 查询。
7. **Heafield, K., Pouzyrevsky, I., Clark, J. H., & Koehn, P. (2013).** *Scalable Modified Kneser-Ney Language Model Estimation*. Proceedings of the 51st Annual Meeting of the Association for Computational Linguistics (ACL 2013), 690–696.  
   KenLM 语言模型训练所采用的 Modified Kneser-Ney 平滑估计方法。
8. **Cho, K., van Merriënboer, B., Gulcehre, C., Bahdanau, D., Bougares, F., Schwenk, H., & Bengio, Y. (2014).** *Learning Phrase Representations using RNN Encoder–Decoder for Statistical Machine Translation*. Proceedings of EMNLP 2014, 1724–1734.  
   端侧零依赖纯 C++ INT8 门控循环单元（GRU）神经精排引擎的模型结构基础。
9. **Devlin, J., Zbib, R., Huang, Z., Lamar, T., Schwartz, R., & Makhoul, J. (2014).** *Fast and Robust Neural Network Joint Models for Statistical Machine Translation*. Proceedings of ACL 2014, 1370–1380.  
   Self-Normalization（自归一化 `log Z` 约束）技术，使端侧神经精排免去全词表 Softmax 归一化即可直接输出近似对数概率。
10. **Grave, E., Joulin, A., & Usunier, N. (2017).** *Improving Neural Language Models with a Continuous Cache*. Proceedings of the 5th International Conference on Learning Representations (ICLR 2017).  
    端侧 128 槽 Neural Continuous Cache 在线自适应、独立记忆桶隔离与上下文纠错自修复机制的理论来源。
11. **Li, X., Grandvalet, Y., & Davoine, F. (2018).** *Explicit Inductive Bias for Transfer Learning with Convolutional Networks* (L2-SP Regularization). Proceedings of the 35th International Conference on Machine Learning (ICML 2018).  
    双语/方言领域自适应微调中的 L2-SP 锚点正则化，防止遗忘基础通用语言分布。

---

## 三、核心开源项目、词库与语料致谢

- **Trime（同文输入法）**（GPL-3.0）：<https://github.com/osfans/trime> — Android 输入法客户端基础架构（基于 v3.2.7 演进）。
- **KenLM**（LGPL-2.1）：<https://github.com/kpu/kenlm> — 内嵌精简查询子集，提供量化 Trie 统计语言模型与零复制 `mmap` 查询。
- **toml++ (`toml.hpp`)**（MIT）：<https://github.com/marzer/tomlplusplus> — 单头文件 C++17 TOML 解析器，驱动原生 `schemas/*.toml` 与桌面端配置。
- **雾凇拼音（rime-ice）**（GPL-3.0）：<https://github.com/iDvel/rime-ice> — 现代汉语拼音词库与基础字频表来源。
- **OpenCC（开放中文转换）**（Apache-2.0）：<https://github.com/BYVoid/OpenCC> — 简繁转换词表来源参考（已转为纯文本 `conv/*.tsv` 由 `hkrime-core` 原生加载）。
- **Rime / librime**（BSD-3-Clause）：<https://github.com/rime/librime> — 历史输入法架构与方案设计参考。
- **Qwen（通义千问）**（Apache-2.0）：<https://github.com/QwenLM/Qwen> — 公开版方言语言模型蒸馏与校验语料辅助。

---

## 四、著作权与方案归属

- **应用图标所有者**：叶月绘梨依
- **客语输入方案（`hakka`）作者**：叶月绘梨依

---

## 五、AI 辅助（AI Assistance）

本项目在工程实现、测试验证、方言语料整理与文档撰写过程中，使用了以下 AI 模型进行辅助：

- **Gemini 4 Neo**
- **GPT-6.3 Astra**
- **DeepSeek 4.1 Flash**
- **Qwen 14B**
