package yc999g.tgxcheck;

/**
 * 内联按钮命中信息（行/列/文案/回调数据）。
 * 独立成类：SignEngine 的键盘解析与 Learning 的学习登记都要用。
 */
    final class BtnHit {
        final byte[] data;
        final String text;
        final int row, col;

        BtnHit(byte[] data, String text, int row, int col) {
            this.data = data;
            this.text = text;
            this.row = row;
            this.col = col;
        }
    }
