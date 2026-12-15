using System.Windows;
using System.Windows.Controls;

namespace FXTradePanel.Wpf;

public partial class ModifyTpSlDialog : Window
{
    private readonly bool _isTp;
    public string SelectedScope => RbBuy.IsChecked == true ? "buy" : RbSell.IsChecked == true ? "sell" : "all";
    public bool IsClear { get; private set; }
    public bool IsBe { get; private set; }
    public double? Pips { get; private set; }

    public ModifyTpSlDialog(bool isTp)
    {
        InitializeComponent();
        _isTp = isTp;
        if (isTp)
        {
            TxtTitle.Text = "Sửa Take Profit (TP)";
            BtnP1.Content = "+10p"; BtnP1.Tag = "10";
            BtnP2.Content = "+20p"; BtnP2.Tag = "20";
            BtnP3.Content = "+30p"; BtnP3.Tag = "30";
            BtnP4.Content = "+50p"; BtnP4.Tag = "50";
        }
        else
        {
            TxtTitle.Text = "Sửa Stop Loss (SL)";
            BtnP1.Content = "BE (Hòa)"; BtnP1.Tag = "BE";
            BtnP2.Content = "-15p"; BtnP2.Tag = "15";
            BtnP3.Content = "-25p"; BtnP3.Tag = "25";
            BtnP4.Content = "-40p"; BtnP4.Tag = "40";
        }
    }

    private void Preset_Click(object sender, RoutedEventArgs e)
    {
        if (sender is Button btn && btn.Tag is string tag)
            TxtValue.Text = tag;
    }

    private void Clear_Click(object sender, RoutedEventArgs e)
    {
        IsClear = true;
        DialogResult = true;
    }

    private void Cancel_Click(object sender, RoutedEventArgs e) => DialogResult = false;

    private void Apply_Click(object sender, RoutedEventArgs e)
    {
        var raw = TxtValue.Text.Trim();
        if (!_isTp && raw.Equals("BE", StringComparison.OrdinalIgnoreCase))
        {
            IsBe = true;
            DialogResult = true;
            return;
        }
        if (double.TryParse(raw, out var val) && val > 0)
        {
            Pips = val;
            DialogResult = true;
            return;
        }
        MessageBox.Show("Vui lòng nhập số pips hợp lệ.", "Thông báo", MessageBoxButton.OK, MessageBoxImage.Warning);
    }
}
