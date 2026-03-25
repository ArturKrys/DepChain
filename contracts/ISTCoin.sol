// SPDX-License-Identifier: MIT
pragma solidity ^0.8.20;

/**
 * @title ISTCoin
 * @notice ERC-20 fungible token for DepChain Stage 2.
 *
 * Properties (fixed by the assignment):
 *   - name:     "IST Coin"
 *   - symbol:   "IST"
 *   - decimals: 2
 *   - supply:   100 000 000 IST  (= 10 000 000 000 base units)
 *
 * Frontrunning mitigation on approve():
 *   The classic ERC-20 approve() has a race condition: if Alice calls
 *   approve(Bob, 100) and then approve(Bob, 50), Bob may observe both
 *   allowances and spend 150. We mitigate this by requiring that any call
 *   to approve() that sets a non-zero value MUST start from a current
 *   allowance of zero. This guarantees Bob can spend at most 100 OR 50,
 *   never 150.
 *   Safe workflow for changing a non-zero allowance:
 *     1. approve(spender, 0)       — reset
 *     2. approve(spender, newAmt)  — set new value
 *   Alternatively use increaseAllowance / decreaseAllowance which do not
 *   suffer from this issue.
 */
contract ISTCoin {

    // -------------------------------------------------------------------------
    // Metadata
    // -------------------------------------------------------------------------

    string  public constant name     = "IST Coin";
    string  public constant symbol   = "IST";
    uint8   public constant decimals = 2;

    uint256 public constant TOTAL_SUPPLY = 100_000_000 * (10 ** uint256(decimals));

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    uint256 private _totalSupply;

    mapping(address => uint256)                            private _balances;
    mapping(address => mapping(address => uint256))        private _allowances;

    // -------------------------------------------------------------------------
    // Events (ERC-20 standard)
    // -------------------------------------------------------------------------

    event Transfer(address indexed from,    address indexed to,      uint256 value);
    event Approval(address indexed owner,   address indexed spender, uint256 value);

    // -------------------------------------------------------------------------
    // Constructor — mints entire supply to deployer
    // -------------------------------------------------------------------------

    constructor() {
        _totalSupply          = TOTAL_SUPPLY;
        _balances[msg.sender] = TOTAL_SUPPLY;
        emit Transfer(address(0), msg.sender, TOTAL_SUPPLY);
    }

    // -------------------------------------------------------------------------
    // ERC-20 view functions
    // -------------------------------------------------------------------------

    function totalSupply() external view returns (uint256) {
        return _totalSupply;
    }

    function balanceOf(address account) external view returns (uint256) {
        return _balances[account];
    }

    function allowance(address owner, address spender) external view returns (uint256) {
        return _allowances[owner][spender];
    }

    // -------------------------------------------------------------------------
    // ERC-20 mutating functions
    // -------------------------------------------------------------------------

    function transfer(address to, uint256 amount) external returns (bool) {
        _transfer(msg.sender, to, amount);
        return true;
    }

    /**
     * @notice Frontrun-safe approve.
     * @dev If `amount` is non-zero, the caller's current allowance for `spender`
     *      MUST be zero. This prevents the double-spend attack where a spender
     *      could consume both the old and new allowance (total > either value).
     *      To update a non-zero allowance: first call approve(spender, 0),
     *      then call approve(spender, newAmount). Or use increaseAllowance /
     *      decreaseAllowance to avoid the reset step.
     */
    function approve(address spender, uint256 amount) external returns (bool) {
        require(
            amount == 0 || _allowances[msg.sender][spender] == 0,
            "ISTCoin: reset allowance to 0 before setting a new non-zero value"
        );
        _approve(msg.sender, spender, amount);
        return true;
    }

    function transferFrom(address from, address to, uint256 amount) external returns (bool) {
        uint256 currentAllowance = _allowances[from][msg.sender];
        require(currentAllowance >= amount, "ISTCoin: insufficient allowance");
        unchecked {
            _allowances[from][msg.sender] = currentAllowance - amount;
        }
        emit Approval(from, msg.sender, _allowances[from][msg.sender]);
        _transfer(from, to, amount);
        return true;
    }

    /**
     * @notice Safely increase an existing allowance without the frontrunning risk.
     */
    function increaseAllowance(address spender, uint256 addedValue) external returns (bool) {
        _approve(msg.sender, spender, _allowances[msg.sender][spender] + addedValue);
        return true;
    }

    /**
     * @notice Safely decrease an existing allowance without the frontrunning risk.
     */
    function decreaseAllowance(address spender, uint256 subtractedValue) external returns (bool) {
        uint256 current = _allowances[msg.sender][spender];
        require(current >= subtractedValue, "ISTCoin: decreased allowance below zero");
        unchecked {
            _approve(msg.sender, spender, current - subtractedValue);
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    function _transfer(address from, address to, uint256 amount) internal {
        require(from != address(0), "ISTCoin: transfer from zero address");
        require(to   != address(0), "ISTCoin: transfer to zero address");
        require(_balances[from] >= amount, "ISTCoin: insufficient balance");
        unchecked {
            _balances[from] -= amount;
            _balances[to]   += amount;
        }
        emit Transfer(from, to, amount);
    }

    function _approve(address owner, address spender, uint256 amount) internal {
        require(owner   != address(0), "ISTCoin: approve from zero address");
        require(spender != address(0), "ISTCoin: approve to zero address");
        _allowances[owner][spender] = amount;
        emit Approval(owner, spender, amount);
    }
}
